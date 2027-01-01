# Undefined cells — reference

A null cell may mean three things: there are no facts, the value is not known,
or there is no value at all. This page describes how Mondrian tells them apart,
how that works, and what to look at when a function is added.

Audience: people who read or display cells, authors of MDX functions, and
Mondrian developers.

---

## TL;DR

| Situation | Result |
| --- | --- |
| No fact rows for `[Sales]` | empty; counts as zero |
| Monthly `[Target]`, at a day | undefined: **unknown** |
| `1 / 0`, average of no facts | undefined: **no value** |
| `[Sales] - [Target]`, at a day | unknown |
| `Filter(days, [Target] > 5)` | no days, and the axis tells that it is *uncertain* |

The rule is: **what is given as certain is certain; when in doubt, the result is
unknown.** There are a few [known limits](#known-limits).

No setting changes this. See [what differs](#coming-from-mondrian-48) from
Mondrian 4.8.

---

## The problem

Sales are known by day, targets by month:

```xml
<MeasureGroup name='Targets' table='target'>
  <DimensionLinks>
    <ForeignKeyLink dimension='Time' foreignKeyColumn='time_id'
        granularityAttribute='Month'/>
```

If `[Target]` were just null at June 4, then `[Sales] - [Target]` would equal
`[Sales]`, as if the target were zero; `Sum(June.Children, [Target])` would be
null although June has a target; and `Filter(June.Children, [Target] > 5)` would
return no day, as if it were known that no day has such a target. None of these
results would look wrong.

`granularityAttribute` is the finest attribute at which the facts are known. It
defaults to the attribute that the foreign key references, if several rows of
the dimension share it, otherwise to the key of the dimension. It has to be
specified only if the foreign key references rows that stand for a coarser
member. It is also available in YAML, as `granularity_attribute`. It changes no
join.

Nor is a target known at a gender, if the table of targets has no customers. It
is known for all genders: at the 'all' member or, in a hierarchy without one, at
the default member. See [unrelated dimensions](#unrelated-dimensions).

If the table of targets has a month instead of the key of a row, link it with
`attribute='Month'`, and nothing else is necessary. Each target is then
[joined to one row for its month](m4-yaml-schema-reference.md#links-to-an-attribute-that-rows-share).

## The three cases

| | Example | In a computation | In a set |
| --- | --- | --- | --- |
| **Empty** | sales of a closed day | counts as zero | counts as zero |
| **Unknown** (`Undefined.UNKNOWN`) | target of a day | the result is unknown | the result is unknown |
| **No value** (`Undefined.NO_VALUE`) | average price of a closed day | the result has no value | the element is ignored |

- An empty value counts as zero in an addition, a comparison, an order, a
  numerator, and in `Avg`, `Min` and the like. `[Sales] = 0` is true where there
  are no sales. Among strings, it counts as the empty string.
- There is no value if a denominator is empty or zero, if an average, minimum,
  maximum, median or variance is that of nothing, or if the result of a function
  is infinite, is not a number, or fails for an arithmetic reason, such as
  `Mod(4, 0)`. But the sum of nothing is empty.
- If one operand has no value and the other is unknown, there is no value.
- An operand might be enough: `FALSE AND x` is false and `TRUE OR x` is true,
  whatever `x` is.
- `Iif`, `CASE`, `IsEmpty` and `CoalesceEmpty` are unknown if what they test is.
- An undefined value comes last in any order.
- `Filter` keeps the elements for which the condition holds for certain.
  `TopCount(S, n, key)` with *u* unknown keys returns the first *n - u* of the
  others: each of the *u* might precede them.
- There are no percentages of a total of zero. `TopPercent` and `BottomPercent`
  then return one element, the highest or the lowest.

A client that knows nothing about this sees an undefined cell as null. Others
use:

| API | Cell | Axis |
| --- | --- | --- |
| `mondrian.olap` | `Cell.getUndefined()` | `Axis.isUncertain()` |
| olap4j | unwrap to `mondrian.olap.Cell` | unwrap to `mondrian.olap.Axis` |
| XMLA | a `Cell` without `FmtValue`; its `Value` is `NaN` if there is no value, absent if it is unknown | a member property named `UNCERTAIN` in `AxisInfo` |

An axis is uncertain if it might have other positions, or have them in another
order. The positions that it has are certain.

### Unrelated dimensions

Targets have no customers. At the 'all' member of Gender they are known, in a
tuple, in an aggregate or alone. Elsewhere it depends on the measure group:

| | At `[F]` | `Aggregate({[F], [M]})` | `Aggregate({[F], [All Gender]})` |
| --- | --- | --- | --- |
| by default | unknown | unknown | a sum is unknown; a minimum, maximum, average or distinct count is known |
| `ignoreUnrelatedDimensions='true'` | unknown | the target of everyone | the target of everyone |
| and `mondrian.olap.agg.IgnoreMeasureForNonJoiningDimension=true` | the target of everyone | the target of everyone | the target of everyone |

A distinct count has each fact once, so all genders include `[F]`, and its facts
make no difference. A sum has them twice.

The property makes no difference to other measure groups.

### Uncertain slicer

In `SELECT … WHERE Filter(days, [Target] > 5)`, it is not known which days the
query is about, so no axis is computed: all are empty and uncertain. A query
without axes returns one cell, which is unknown, has neither format nor colors,
and does not allow drill-through. The slicer axis has the members that belong
there for certain, and tells that it is uncertain.

This is the rule of sets applied to the whole query. It also hides what does not
depend on the slicer, such as a constant: whether an expression does is not
always known.

Mondrian evaluates the axes once before that, to find their members. If that
fails, the query fails, as it does with a certain slicer.

### NON EMPTY

A position stays if a fact exists for a measure that its cells read, even if the
cells are undefined or are errors. With targets by month and sales by day:

| Cells | `NON EMPTY {June, June 1, June 2}` |
| --- | --- |
| `[Sales] - [Target]` | the month, and the days that have sales |
| `[Target]` | the month: no target belongs to a day |

It also stays, facts or not, if the author of a formula wrote a value for it.
What never keeps a position is the zero that stands for
"no facts" in a computation. On a day without sales:

| Cell | Value | The day |
| --- | --- | --- |
| `1` | 1 | stays |
| `[Sales] + 1` | 1 | stays |
| `CoalesceEmpty([Sales], 0)` | 0 | stays: this zero was written |
| `[Sales] * 2` | empty | goes |
| `null` | empty | goes: the author wrote an empty cell |

`NonEmptyCrossJoin` looks for facts of the stored measures that the query uses,
not at the values of formulas: `[Sales] + 1` keeps no tuple without sales.

The axis is uncertain if it is not known which facts count: another axis is
uncertain, or a formula did not read all that it might, because a condition is
unknown.

### Known limits

- **XMLA, tabular format.** It has no place for the `UNCERTAIN` property, so a
  client cannot tell that an axis is uncertain.
- **Recursive formulas.** One that reads an unknown value and never ends is
  unknown, instead of failing with "Infinite loop".

### Coming from Mondrian 4.8

Up to version 4.8.1.34, Mondrian did not tell the three cases apart. Every
difference is one of these:

| What differs | Example | Before | Now |
| --- | --- | --- | --- |
| Empty counts as zero | `Avg` of 5 and empty | 5 | 2.5 |
| | `[Sales] < 1`, no sales | false | true |
| | `[Sales] / 10`, no sales | empty | 0 |
| What was empty, infinite or `NaN` is undefined | `1 / 0` | infinity | no value |
| | `[Sales] - [Target]`, at a day | same as `[Sales]` | unknown |
| The property `IgnoreMeasureForNonJoiningDimension` leaves out no total | `([Target], [All Gender])`, if it is true | empty | the target |
| Members without facts take part | `NON EMPTY BottomCount(days, 3, [Sales])` | the three days that sold least | none, if three days sold nothing: they are the lowest, and `NON EMPTY` leaves them out |

The property `mondrian.olap.NullDenominatorProducesNull` does not exist any
more, since a division by an empty value has no value.

---

## How it works

**State.** While an expression is evaluated, `RolapEvaluator` holds why it is
undefined so far (`Evaluator.setUndefined`, `getUndefined`). A function is an
*operation*: it starts with a clean state, and adds its own to that of the
enclosing one when it ends.

**One place for all functions.** `ResolvedFunCall` wraps every compiled call in
`OperationCalc`. If the call is undefined, then

- a member, tuple, string, level, etc. is null;
- a set is empty, unless the function declares that its elements are certain;
- an exception does not count, because its cause might be the undefined operand.
  It does count if it comes from an operation that has no undefined operand, or
  if it is a database error, a cancellation or a limit.

So a function that knows nothing about undefined values never returns a wrong
result. At worst it returns less than it could.

**Loading.** Mondrian evaluates an expression several times: the first passes
find out which cells to load. As long as cells are missing, `getUndefined()`
returns null, therefore a pass goes through the whole expression, as if nothing
were undefined. So an undefined operand does not add SQL queries.

**Facts.** `Evaluator.haveData` evaluates the expression again and notes which
rows the stored measures find facts for.

**SQL.** `RolapNativeRegistry` lets SQL compute a set only if it cannot meet an
undefined value; otherwise the set is computed in memory. `EmptyInSql` writes
the conditions and the sort keys where an empty value has to count as zero.

### Declaring that a function is safe

Override `FunDef.returnsOnlyCertainElements()` if every element that the
function returns belongs there whatever the unknown value is, that is, if an
element does not depend on those that may be missing:

| Function | Why its elements are certain |
| --- | --- |
| `Filter` | whether an element fulfills the condition does not depend on the others |
| `{}`, `Union`, `Intersect`, `Crossjoin`, `NonEmptyCrossJoin`, `Distinct`, `Generate` | an element comes from elements that are certain |
| `Order`, `Hierarchize`, `AS`, `Cache` | same elements as the argument |
| `Except` | same as the first set; empty if the *second* set is undefined |
| `Iif` | same as the branch; empty if the condition is undefined |
| `TopCount`, `BottomCount`, `DrilldownLevelTop`, `DrilldownLevelBottom` | the first *n - u*; empty if the set or the number is undefined |

If only some of the arguments make the elements uncertain, the function returns
true, but has to check these arguments with `getUndefined()` or
`evaluateApart()`, as `Except` does.

Do not declare a function that depends on positions or on totals: `Head`,
`Tail`, `Subset`, `Item`, `TopSum`, `LastPeriods`, `VisualTotals`,
`ToggleDrillState`. In doubt, declare nothing.

---

## Where the code is

| File | Why |
| --- | --- |
| `MondrianSchema.xml`, `mondrian.xsd`, `RolapSchemaLoader`, `M4CubeBuilder`, `M4CubeIngester` | `granularityAttribute` |
| `RolapMeasureGroup`, `RolapCube` | whether a measure is known at a member |
| `Evaluator`, `RolapEvaluator`, `RolapEvaluatorRoot`, `RolapDependencyTestingEvaluator` | state of the evaluation, search for facts |
| `RolapNamedSetEvaluator` | a named set is evaluated once; it keeps its state for those who read it, or its current element or ordinal |
| `ResolvedFunCall`, `TupleValueCalc`, `RolapProfilingEvaluator` | wrap function calls; see through the wrapper |
| `FunDef`, and the functions of the table above | `returnsOnlyCertainElements()` |
| `FunUtil` | aggregates, sorts and `AND`/`OR`: elements without value, unknown ones, empty ones |
| `BuiltinFunTable`, `ComparisonFunDef` | arithmetic, division, comparisons with an empty value |
| `CaseTestFunDef`, `CaseMatchFunDef`, `IifFunDef`, `CoalesceEmptyFunDef`, `IsEmptyFunDef` | do not choose if the condition is undefined |
| `TopBottomCountFunDef`, `TopBottomPercentSumFunDef`, `DrilldownLevelTopBottomFunDef`, `RankFunDef`, `OrderFunDef` | ranks with unknown keys; elements without facts take part |
| `AggregateFunDef`, `AbstractAggregateFunDef`, `LinReg`, `GenerateFunDef`, `JavaFunDef`, `LastNonEmptyUdf`, `CrossJoinFunDef` | elements without value, results that are not a number, facts |
| `RolapAggregator` | aggregates that have no value without facts |
| `RolapNativeRegistry`, `RolapNative`, `RolapNativeSet`, `RolapNativeFilter`, `RolapNativeTopCount`, `NativeEvaluator`, `CalcitePlannerAdapters` | when SQL may compute a set, and how |
| `RolapResult`, `RolapCell`, `RolapAxis`, `RolapConnection` | undefined cells, uncertain axes and slicer, NON EMPTY |
| `Cell`, `Axis`, and `mondrian.olap4j` | what clients see |

## Tests

| Test | What it checks |
| --- | --- |
| `UndefinedCellTest` | each rule on an example; SQL and memory give the same sets, with and without NON EMPTY; the number of SQL queries |
| `UndefinedCellTableTest` | thousands of formulas: the unknown value is replaced by several known ones; a cell that is given as certain has to be the same for all of them, and an element of an axis has to be there for all of them |
| `UndefinedFunctionTableTest` | the same for each function of the function table, each argument in turn being uncertain |
| `RandomQuestionTest`, `RandomGroupTest` | random questions, compared with a program that reads all facts for each value |
| `OriginalEngineTest` | the same questions to version 4.8.1.34: no difference where every cell has facts, and only those of the [table above](#coming-from-mondrian-48) elsewhere |
| `GranularityAttributeYamlRoundTripTest` | `granularity_attribute` |

`UndefinedFunctionTableTest` reads the function table, so it calls a new
function without any change to the test. It fails if it has no argument that suits the
function: add one to `ARGUMENTS`, or a call to `SPECIAL_CALLS`.

## When adding code

1. Run the three `Undefined*` tests and `OriginalEngineTest`. If a rule changes
   on purpose, `Calculator.Change` has to list it.
2. A new function needs nothing, unless it has to return more than an empty set.
3. If a function builds its result out of a `Calc` that it recognizes by class
   (`instanceof X.CalcImpl`), use `isWrapperFor` and `unwrap` instead: the call
   may be wrapped.
4. If a new kind of set is computed in SQL, `RolapNativeRegistry` has to know
   whether it reads values (`RolapNative.dependsOnValues`).
5. New code that evaluates a sort key, a condition or a value *for an element of
   a set* has to go through `FunUtil.evaluateElement`, otherwise an element
   without value makes the whole set undefined. That is over-cautious, not
   wrong.
