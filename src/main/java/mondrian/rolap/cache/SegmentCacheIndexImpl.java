/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2011-2014 Pentaho and others
// All Rights Reserved.
*/
package mondrian.rolap.cache;

import mondrian.olap.QueryCanceledException;
import mondrian.olap.Util;
import mondrian.rolap.BitKey;
import mondrian.rolap.agg.*;
import mondrian.server.Execution;
import mondrian.spi.*;
import mondrian.util.*;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.PrintWriter;
import java.sql.Statement;
import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;

/**
 * Data structure that identifies which segments contain cells.
 *
 * <p>Not thread safe.</p>
 *
 * @author Julian Hyde
 */
public class SegmentCacheIndexImpl implements SegmentCacheIndex {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(SegmentCacheIndexImpl.class);

    private final Map<List, List<SegmentHeader>> bitkeyMap =
        new HashMap<List, List<SegmentHeader>>();

    /**
     * The fact map allows us to spot quickly which
     * segments have facts relating to a given header.
     */
    private final Map<List, FactInfo> factMap =
        new HashMap<List, FactInfo>();

    /**
     * The fuzzy fact map allows us to spot quickly which
     * segments have facts relating to a given header, but doesn't
     * consider the compound predicates in the key. This allows
     * flush operations to be consistent.
     */
    // TODO Get rid of the fuzzy map once we have a way to parse
    // compound predicates into rich objects that can be serialized
    // as part of the SegmentHeader.
    private final Map<List, FuzzyFactInfo> fuzzyFactMap =
        new HashMap<List, FuzzyFactInfo>();

    private final Map<SegmentHeader, HeaderInfo> headerMap =
        new HashMap<SegmentHeader, HeaderInfo>();

    /**
     * Loads that have not reported back yet, by the header <em>instance</em>
     * they were started with.
     *
     * <p>A flush takes a segment that is still loading out of
     * {@link #headerMap}, so that queries that start afterwards load it again.
     * There can then be several loads with equal headers in flight, and each
     * must complete its own future.</p>
     */
    private final Map<SegmentHeader, HeaderInfo> loads =
        new IdentityHashMap<SegmentHeader, HeaderInfo>();

    private final Thread thread;

    /**
     * Creates a SegmentCacheIndexImpl.
     *
     * @param thread Thread that must be used to execute commands.
     */
    public SegmentCacheIndexImpl(Thread thread) {
        this.thread = thread;
        assert thread != null;
    }

    public static List makeConverterKey(SegmentHeader header) {
        return Arrays.asList(
            header.schemaName,
            header.schemaChecksum,
            header.cubeName,
            header.rolapStarFactTableName,
            header.measureName,
            header.compoundPredicates);
    }

    public static List makeConverterKey(CellRequest request, AggregationKey key)
    {
        return Arrays.asList(
            request.getMeasure().getStar().getSchema().getName(),
            request.getMeasure().getStar().getSchema().getChecksum(),
            request.getMeasure().getCubeName(),
            request.getMeasure().getStar().getFactTable().getAlias(),
            request.getMeasure().getName(),
            // #106: append the predicate-grant security key so this
            // request-derived converter key matches the header-derived key
            // (header.compoundPredicates already carries the key from
            // SegmentBuilder.toHeader). Without this the converter lookup
            // misses for a secured load.
            mondrian.rolap.agg.SegmentCacheManager.withPredicateSecurityKey(
                key.getCondition().toHeader(),
                request.getMeasure(),
                key.getStar()));
    }

    public List<SegmentHeader> locate(
        String schemaName,
        ByteString schemaChecksum,
        String cubeName,
        String measureName,
        String rolapStarFactTableName,
        BitKey constrainedColsBitKey,
        Map<String, Comparable> coordinates,
        List<String> compoundPredicates)
    {
        checkThread();

        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace(
                "SegmentCacheIndexImpl("
                + System.identityHashCode(this)
                + ")locate:"
                + "\nschemaName:" + schemaName
                + "\nschemaChecksum:" + schemaChecksum
                + "\ncubeName:" + cubeName
                + "\nmeasureName:" + measureName
                + "\nrolapStarFactTableName:" + rolapStarFactTableName
                + "\nconstrainedColsBitKey:" + constrainedColsBitKey
                + "\ncoordinates:" + coordinates
                + "\ncompoundPredicates:" + compoundPredicates);
        }

        List<SegmentHeader> list = Collections.emptyList();
        final List starKey =
            makeBitkeyKey(
                schemaName,
                schemaChecksum,
                cubeName,
                rolapStarFactTableName,
                constrainedColsBitKey,
                measureName,
                compoundPredicates);
        final List<SegmentHeader> headerList = bitkeyMap.get(starKey);
        if (headerList == null) {
            LOGGER.trace(
                "SegmentCacheIndexImpl("
                + System.identityHashCode(this)
                + ").locate:NOMATCH");
            return Collections.emptyList();
        }
        for (SegmentHeader header : headerList) {
            if (matches(header, coordinates, compoundPredicates)) {
                // Be lazy. Don't allocate a list unless there is at least one
                // entry.
                if (list.isEmpty()) {
                    list = new ArrayList<SegmentHeader>();
                }
                list.add(header);
            }
        }
        if (LOGGER.isTraceEnabled()) {
            final StringBuilder sb =
                new StringBuilder(
                    "SegmentCacheIndexImpl("
                    + System.identityHashCode(this)
                    + ").locate:MATCH");
            for (SegmentHeader header : list) {
                sb.append("\n");
                sb.append(header.toString());
            }
            LOGGER.trace(sb.toString());
        }
        return list;
    }

    public void add(
        SegmentHeader header,
        SegmentBuilder.SegmentConverter converter,
        boolean loading)
    {
        checkThread();

        LOGGER.debug(
            "SegmentCacheIndexImpl("
            + System.identityHashCode(this)
            + ").add:\n"
            + header.toString());

        HeaderInfo headerInfo = headerMap.get(header);
        if (headerInfo == null) {
            headerInfo = new HeaderInfo(
                loading
                    ? new SlotFuture<SegmentBody>()
                    : null);
            headerMap.put(header, headerInfo);
        }
        if (loading) {
            loads.put(header, headerInfo);
        }

        indexLists(header, converter);
    }

    /**
     * Adds a header to the three lookup lists, under that header's own keys.
     *
     * @param header Header to index
     * @param converter Converter to remember for the fact table, or null
     */
    private void indexLists(
        SegmentHeader header,
        SegmentBuilder.SegmentConverter converter)
    {
        final List bitkeyKey = makeBitkeyKey(header);
        List<SegmentHeader> headerList = bitkeyMap.get(bitkeyKey);
        if (headerList == null) {
            headerList = new ArrayList<SegmentHeader>();
            bitkeyMap.put(bitkeyKey, headerList);
        }
        if (!headerList.contains(header)) {
            headerList.add(header);
        }

        final List factKey = makeFactKey(header);
        FactInfo factInfo = factMap.get(factKey);
        if (factInfo == null) {
            factInfo = new FactInfo();
            factMap.put(factKey, factInfo);
        }
        if (!factInfo.headerList.contains(header)) {
            factInfo.headerList.add(header);
        }
        if (converter != null) {
            factInfo.converter = converter;
        }

        final List fuzzyFactKey = makeFuzzyFactKey(header);
        FuzzyFactInfo fuzzyFactInfo = fuzzyFactMap.get(fuzzyFactKey);
        if (fuzzyFactInfo == null) {
            fuzzyFactInfo = new FuzzyFactInfo();
            fuzzyFactMap.put(fuzzyFactKey, fuzzyFactInfo);
        }
        if (!fuzzyFactInfo.headerList.contains(header)) {
            fuzzyFactInfo.headerList.add(header);
        }
    }

    /**
     * Removes a header from the three lookup lists, under that header's own
     * keys, dropping any list that becomes empty.
     *
     * @param header Header to un-index
     */
    private void unindexLists(SegmentHeader header) {
        final List factKey = makeFactKey(header);
        final FactInfo factInfo = factMap.get(factKey);
        if (factInfo != null) {
            factInfo.headerList.remove(header);
            if (factInfo.headerList.isEmpty()) {
                factMap.remove(factKey);
            }
        }

        final List fuzzyFactKey = makeFuzzyFactKey(header);
        final FuzzyFactInfo fuzzyFactInfo = fuzzyFactMap.get(fuzzyFactKey);
        if (fuzzyFactInfo != null) {
            fuzzyFactInfo.headerList.remove(header);
            if (fuzzyFactInfo.headerList.isEmpty()) {
                fuzzyFactMap.remove(fuzzyFactKey);
            }
        }

        final List bitkeyKey = makeBitkeyKey(header);
        final List<SegmentHeader> headerList = bitkeyMap.get(bitkeyKey);
        if (headerList != null) {
            headerList.remove(header);
            if (headerList.isEmpty()) {
                bitkeyMap.remove(bitkeyKey);
            }
        }
    }

    public boolean update(
        SegmentHeader oldHeader,
        SegmentHeader newHeader)
    {
        checkThread();

        LOGGER.trace(
            "SegmentCacheIndexImpl.update: Updating header from:\n"
            + oldHeader.toString()
            + "\n\nto\n\n"
            + newHeader.toString());
        final HeaderInfo headerInfo = headerMap.get(oldHeader);
        if (headerInfo == null) {
            // The old header is not in the index: it was removed while its
            // load was still in flight. Carrying on would put a NULL VALUE
            // into headerMap under the new header, and every later read of
            // that entry then fails with "Cannot read field ... because x0 is
            // null" -- a corrupt index reported as a mystery NPE from
            // whichever query happened to touch it next.
            LOGGER.debug(
                "SegmentCacheIndexImpl.update: old header is not in the "
                + "index; nothing to update");
            return false;
        }
        if (headerInfo.isLoading()) {
            // There is no body to carve the region out of yet, and what is
            // being loaded may predate the flush.
            remove(oldHeader);
            return false;
        }
        // Un-index the old header under ITS keys and index the new one under
        // ITS OWN. The two headers do not necessarily key alike -- the lookup
        // keys include the measure and the compound predicates, not just the
        // constrained-column bit key -- and removing the old while adding the
        // new under the old's keys leaves the new header in a list that
        // headerMap knows nothing about. locate() then hands that header to
        // getFuture(), which dereferences the missing entry.
        headerMap.remove(oldHeader);
        unindexLists(oldHeader);
        headerMap.put(newHeader, headerInfo);
        indexLists(newHeader, null);
        return true;
    }

    public boolean loadSucceeded(SegmentHeader header, SegmentBody body) {
        checkThread();

        final HeaderInfo headerInfo = loads.remove(header);
        if (headerInfo == null) {
            LOGGER.trace("loadSucceeded: Load was cancelled " + header);
            return false;
        }
        if (headerInfo.isLoading()) {
            headerInfo.slot.put(body);
        }
        // Cleanup the HeaderInfo
        headerInfo.stmt = null;
        headerInfo.clients.clear();
        return headerMap.get(header) == headerInfo;
    }

    public void loadFailed(SegmentHeader header, Throwable throwable) {
        checkThread();

        final HeaderInfo headerInfo = loads.remove(header);
        if (headerInfo == null || !headerInfo.isLoading()) {
            LOGGER.trace("loadFailed: Not loading " + header);
            return;
        }
        headerInfo.slot.fail(throwable);
        if (headerMap.get(header) == headerInfo) {
            remove(header);
        }
        // Cleanup the HeaderInfo
        headerInfo.stmt = null;
        headerInfo.clients.clear();
    }

    public void failLoads(Throwable throwable) {
        checkThread();

        for (SegmentHeader header
            : new ArrayList<SegmentHeader>(loads.keySet()))
        {
            loadFailed(header, throwable);
        }
    }

    public void remove(SegmentHeader header) {
        checkThread();

        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace(
                "SegmentCacheIndexImpl("
                + System.identityHashCode(this)
                + ").remove:\n"
                + header.toString(),
                new Throwable("Removal."));
        } else {
            LOGGER.debug(
                "SegmentCacheIndexImpl.remove:\n"
                + header.toString());
        }

        final HeaderInfo headerInfo = headerMap.get(header);
        if (headerInfo == null) {
            LOGGER.debug(
                "SegmentCacheIndexImpl("
                + System.identityHashCode(this)
                + ").remove:UNKNOWN HEADER");
            return;
        }

        // If the segment is still loading, the entry stays in loads: whoever
        // is waiting for it gets the result, but nobody else can find it.
        headerMap.remove(header);
        unindexLists(header);
    }

    private void checkThread() {
        assert thread == Thread.currentThread()
            : "expected " + thread + ", but was " + Thread.currentThread();
    }

    public static boolean matches(
        SegmentHeader header,
        Map<String, Comparable> coords,
        List<String> compoundPredicates)
    {
        if (!header.compoundPredicates.equals(compoundPredicates)) {
            return false;
        }
        for (Map.Entry<String, Comparable> entry : coords.entrySet()) {
            // Check if the segment explicitly excludes this coordinate.
            final SegmentColumn excludedColumn =
                header.getExcludedRegion(entry.getKey());
            if (excludedColumn != null) {
                final SortedSet<Comparable> values =
                    excludedColumn.getValues();
                if (values == null || values.contains(entry.getValue())) {
                    return false;
                }
            }
            // Check if the dimensionality of the segment intersects
            // with the coordinate.
            final SegmentColumn constrainedColumn =
                header.getConstrainedColumn(entry.getKey());
            if (constrainedColumn == null) {
                // One of the required column/value pairs is not a constraining
                // column for the header. This will not happen if the header
                // has been acquired from bitkeyMap, but may happen if a list
                // of mixed-dimensionality headers is being scanned.
                return false;
            }
            final SortedSet<Comparable> values =
                constrainedColumn.getValues();
            if (values != null
                && !values.contains(entry.getValue()))
            {
                return false;
            }
        }
        return true;
    }

    public List<SegmentHeader> intersectRegion(
        String schemaName,
        ByteString schemaChecksum,
        String cubeName,
        String measureName,
        String rolapStarFactTableName,
        SegmentColumn[] region)
    {
        checkThread();

        final List factKey = makeFuzzyFactKey(
            schemaName,
            schemaChecksum,
            cubeName,
            rolapStarFactTableName,
            measureName);
        final FuzzyFactInfo factInfo = fuzzyFactMap.get(factKey);
        List<SegmentHeader> list = Collections.emptyList();
        if (factInfo == null) {
            return list;
        }
        for (SegmentHeader header : factInfo.headerList) {
            if (!headerMap.containsKey(header)) {
                continue;
            }
            if (intersects(header, region)) {
                // Be lazy. Don't allocate a list unless there is at least one
                // entry.
                if (list.isEmpty()) {
                    list = new ArrayList<SegmentHeader>();
                }
                list.add(header);
            }
        }
        return list;
    }

    private boolean intersects(
        SegmentHeader header,
        SegmentColumn[] region)
    {
        // most selective condition first
        if (region.length == 0) {
            return true;
        }
        for (SegmentColumn regionColumn : region) {
            final SegmentColumn headerColumn =
                header.getConstrainedColumn(regionColumn.getColumnExpression());
            if (headerColumn == null) {
                // If the segment header doesn't contain a column specified
                // by the region, then it always implicitly intersects.
                // This allows flush operations to be valid.
                return true;
            }
            final SortedSet<Comparable> regionValues =
                regionColumn.getValues();
            final SortedSet<Comparable> headerValues =
                headerColumn.getValues();
            if (headerValues == null || regionValues == null) {
                // This is a wildcard, so it always intersects.
                return true;
            }
            for (Comparable myValue : regionValues) {
                if (headerValues.contains(myValue)) {
                    return true;
                }
            }
        }
        return false;
    }

    public void printCacheState(PrintWriter pw) {
        checkThread();
        final List<List<SegmentHeader>> values =
            new ArrayList<List<SegmentHeader>>(
                bitkeyMap.values());
        Collections.sort(
            values,
            new Comparator<List<SegmentHeader>>() {
                public int compare(
                    List<SegmentHeader> o1,
                    List<SegmentHeader> o2)
                {
                    if (o1.size() == 0) {
                        return -1;
                    }
                    if (o2.size() == 0) {
                        return 1;
                    }
                    return o1.get(0).getUniqueID()
                        .compareTo(o2.get(0).getUniqueID());
                }
            });
        for (List<SegmentHeader> key : values) {
            final List<SegmentHeader> headerList =
                new ArrayList<SegmentHeader>(key);
            Collections.sort(
                headerList,
                new Comparator<SegmentHeader>() {
                    public int compare(SegmentHeader o1, SegmentHeader o2) {
                        return o1.getUniqueID().compareTo(o2.getUniqueID());
                    }
                });
            for (SegmentHeader header : headerList) {
                pw.println(header.getDescription());
            }
        }
    }

    public Future<SegmentBody> getFuture(Execution exec, SegmentHeader header) {
        checkThread();
        HeaderInfo hi = headerMap.get(header);
        if (hi == null) {
            // The header was flushed after locate() handed it back. There is
            // no load to wait for; answering null is what the caller already
            // handles for "not currently loading".
            return null;
        }
        if (!hi.clients.contains(exec)) {
            hi.clients.add(exec);
        }
        return hi.slot;
    }

    public void linkSqlStatement(SegmentHeader header, Statement stmt) {
        checkThread();
        final HeaderInfo headerInfo = loads.get(header);
        if (headerInfo == null) {
            // Cancelled while the statement was being prepared: nothing to
            // link it to.
            return;
        }
        headerInfo.stmt = stmt;
    }

    public boolean contains(SegmentHeader header) {
        return headerMap.containsKey(header) || loads.containsKey(header);
    }

    public boolean isLoading(SegmentHeader header) {
        checkThread();
        return loads.containsKey(header);
    }

    public void cancel(Execution exec) {
        checkThread();
        List<SegmentHeader> toRemove = new ArrayList<SegmentHeader>();
        for (Entry<SegmentHeader, HeaderInfo> entry : loads.entrySet()) {
            final HeaderInfo headerInfo = entry.getValue();
            if (headerInfo.clients.remove(exec)
                && headerInfo.isLoading()
                && headerInfo.clients.isEmpty())
            {
                toRemove.add(entry.getKey());
            }
        }
        for (HeaderInfo headerInfo : headerMap.values()) {
            headerInfo.clients.remove(exec);
        }
        // Make sure to cleanup the orphaned segments.
        final Set<Statement> statements =
            Collections.newSetFromMap(
                new IdentityHashMap<Statement, Boolean>());
        for (SegmentHeader header : toRemove) {
            final HeaderInfo cancelled = loads.get(header);
            if (cancelled == null) {
                continue;
            }
            if (cancelled.stmt != null) {
                statements.add(cancelled.stmt);
            }
            loadFailed(
                header,
                new QueryCanceledException(
                    "Canceling due to an absence of interested parties."));
        }
        // A statement loads several segments, and others may wait for some.
        for (HeaderInfo headerInfo : loads.values()) {
            statements.remove(headerInfo.stmt);
        }
        for (Statement stmt : statements) {
            // We only want to cancel the statement, but we can't close it.
            // Some drivers will not notice the interruption flag on their
            // own thread before a considerable time has passed. If we were
            // using a pooling layer, calling close() would make the
            // underlying connection available again, despite the first
            // statement still being processed. Some drivers will fail
            // there. It is therefore important to close and release the
            // resources on the proper thread, namely, the thread which
            // runs the actual statement.
            Util.cancelStatement(stmt);
        }
    }

    public SegmentBuilder.SegmentConverter getConverter(
        String schemaName,
        ByteString schemaChecksum,
        String cubeName,
        String rolapStarFactTableName,
        String measureName,
        List<String> compoundPredicates)
    {
        checkThread();

        final List factKey = makeFactKey(
            schemaName,
            schemaChecksum,
            cubeName,
            rolapStarFactTableName,
            measureName,
            compoundPredicates);
        final FactInfo factInfo = factMap.get(factKey);
        if (factInfo == null) {
            return null;
        }
        return factInfo.converter;
    }

    public void setConverter(
        String schemaName,
        ByteString schemaChecksum,
        String cubeName,
        String rolapStarFactTableName,
        String measureName,
        List<String> compoundPredicates,
        SegmentBuilder.SegmentConverter converter)
    {
        checkThread();

        final List factKey = makeFactKey(
            schemaName,
            schemaChecksum,
            cubeName,
            rolapStarFactTableName,
            measureName,
            compoundPredicates);
        final FactInfo factInfo = factMap.get(factKey);
        assert factInfo != null : "should have called 'add' first";
        if (factInfo == null) {
            return;
        }
        factInfo.converter = converter;
    }

    private List makeBitkeyKey(SegmentHeader header) {
        return makeBitkeyKey(
            header.schemaName,
            header.schemaChecksum,
            header.cubeName,
            header.rolapStarFactTableName,
            header.constrainedColsBitKey,
            header.measureName,
            header.compoundPredicates);
    }

    private List makeBitkeyKey(
        String schemaName,
        ByteString schemaChecksum,
        String cubeName,
        String rolapStarFactTableName,
        BitKey constrainedColsBitKey,
        String measureName,
        List<String> compoundPredicates)
    {
        return Arrays.asList(
            schemaName,
            schemaChecksum,
            cubeName,
            rolapStarFactTableName,
            constrainedColsBitKey,
            measureName,
            compoundPredicates);
    }

    private List makeFactKey(SegmentHeader header) {
        return makeFactKey(
            header.schemaName,
            header.schemaChecksum,
            header.cubeName,
            header.rolapStarFactTableName,
            header.measureName,
            header.compoundPredicates);
    }

    private List makeFactKey(
        String schemaName,
        ByteString schemaChecksum,
        String cubeName,
        String rolapStarFactTableName,
        String measureName,
        List<String> compoundPredicates)
    {
        return Arrays.asList(
            schemaName,
            schemaChecksum,
            cubeName,
            rolapStarFactTableName,
            measureName,
            compoundPredicates);
    }

    private List makeFuzzyFactKey(SegmentHeader header) {
        return makeFuzzyFactKey(
            header.schemaName,
            header.schemaChecksum,
            header.cubeName,
            header.rolapStarFactTableName,
            header.measureName);
    }

    private List makeFuzzyFactKey(
        String schemaName,
        ByteString schemaChecksum,
        String cubeName,
        String rolapStarFactTableName,
        String measureName)
    {
        return Arrays.asList(
            schemaName,
            schemaChecksum,
            cubeName,
            rolapStarFactTableName,
            measureName);
    }

    private static class FactInfo {
        private final List<SegmentHeader> headerList =
            new ArrayList<SegmentHeader>();

        private SegmentBuilder.SegmentConverter converter;

        FactInfo() {
        }
    }

    private static class FuzzyFactInfo {
        private final List<SegmentHeader> headerList =
            new ArrayList<SegmentHeader>();

        FuzzyFactInfo() {
        }
    }

    /**
     * A private class that we use in the index to track who was interested in
     * which headers, the SQL statement that is populating it and a future
     * object which we pass to clients.
     */
    private static class HeaderInfo {
        /**
         * The SQL statement populating this header.
         * Will be null until the SQL thread calls us back to register it.
         */
        private Statement stmt;
        /**
         * The future object to pass on to clients.
         */
        private final SlotFuture<SegmentBody> slot;
        /**
         * A list of clients interested in this segment.
         */
        private final List<Execution> clients =
            new CopyOnWriteArrayList<Execution>();

        HeaderInfo(SlotFuture<SegmentBody> slot) {
            this.slot = slot;
        }

        boolean isLoading() {
            return slot != null && !slot.isDone();
        }
    }
}

// End SegmentCacheIndexImpl.java
