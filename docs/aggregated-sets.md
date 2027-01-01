# Formulas for several members at once — reference

A cell may be about several members at once: those of `Aggregate`, of a visual
total, or of a slicer with several positions. This page tells how Mondrian
computes a formula for them.

Audience: authors of schemas and MDX queries, and Mondrian developers.

---

## TL;DR

**The formula comes first, the set comes last.** Each measure that the formula
reads is totalled over the set, and the formula is computed from these totals.

| Price = sales / units | Drinks | Food | Both |
| --- | --- | --- | --- |
| Sales | 48,836.21 | 409,035.59 | 457,871.80 |
| Units | 24,597 | 191,940 | 216,537 |
| Price | 1.9855 | 2.1311 | **2.1145**, not 4.1165 |

This holds for all of them, whatever `SOLVE_ORDER` and
`mondrian.rolap.SolveOrderMode` are:

- `Aggregate({[Drink], [Food]})`, in a calculated member of any dimension;
- `Aggregate({[Drink], [Food]}, [Measures].[Price])`;
- `VisualTotals({[All Products], [Drink], [Food]})`;
- `WHERE {[Drink], [Food]}`;
- a total that a role sees in part (`rollupPolicy='partial'`).

If you do want to add up a formula, use `Sum(set, formula)`. It does what it
says.

## How a measure is totalled

| | Sum, count | Minimum, maximum | Average | Distinct count |
| --- | --- | --- | --- | --- |
| Facts that two elements of `Aggregate` or `VisualTotals` have | twice | once | once | once |
| Facts that two elements of `WHERE` have | once | once | once | once |
| No members | empty | no value | no value | empty |
| A calculated member in the set | its value | its value | error | error |

An average and a distinct count need the facts of each member, and a calculated
member has none of its own.

`Aggregate` and `VisualTotals` add up a list. `WHERE` is a condition, as in SQL:
a fact meets it or not. Two elements have facts in common if

- they are the same: `{[Drink], [Drink]}`;
- one contains the other: `{[USA], [CA]}`, or `{([USA], [All Gender]), ([CA],
  [F])}`;
- they overlap: both elements of `{([USA], [F]), ([CA], [All Gender])}` have the
  women of California. There are 131,558 units of women, and 37,989 of men in California:
  169,547, and not 206,306.

A calculated member in `WHERE` has no facts of its own, so its value is added,
once. A visual total stands for the members that it is a total of.

In a parent-child hierarchy, a manager is her whole team, and her data member is
she alone. `[Sheri Nowmer]` contains `[Sheri Nowmer].DataMember`, so
`WHERE {[Sheri Nowmer].DataMember, [Sheri Nowmer]}` is the salary of the team:
39,431.67. A data member has nothing in common with the other members of the team.
They are two members, with the same name and different unique names.

The cells of the manager have the same values with a closure table and without.
Without one, Mondrian lists the members of the team, and each manager has an SQL
statement of her own, except on [PostgreSQL](#a-set-for-each-row). With one, a
statement reads many managers at once, and is shorter. So a
closure table is advisable for a large tree. The salaries of all 1,156 employees
of FoodMart, 111 of whom are managers, take 113 statements and 1.2 seconds
without it, and 2 statements and 0.1 seconds with it.

A formula makes of an empty total what it makes of it elsewhere: without
members, `[Unit Sales] + 1000` is 1,000, and the price is null.

If a measure is [not known](undefined-cells.md) for a member of the set, neither
is its total. A total that a role does not see (`rollupPolicy='hidden'`) is not
known, alone or in a set, even if the set has all members that the role sees.
Where each fact counts once, as in `WHERE` or in a distinct count, a member that
another one contains makes no difference.

A set of members is made of the facts of these members, and of no others. Even
all members of a level leave out the facts that have no member of it, for example
those without a product.

A list of members, or a `CrossJoin` of lists, has no limit. Tuples that are not
all combinations of some members make a long condition: 500 pairs of a customer
and a product are 1,000 comparisons, which is the limit. More of them are an
error.

On PostgreSQL, such tuples have no limit either, because it looks up each fact
in the list of their keys. Two kinds of members still need comparisons, but only
one list of the other keys for each of them:

- a member of a parent-child hierarchy, which has no key, but all members below
  it;
- a member whose key is a text that an SQL expression computes, because the type
  of the expression in the database is not known.

## A set for each row

Each row of a table may have a set of its own: the days until each day, or the
members of each region that a role sees. On PostgreSQL, one statement reads
them all:

1. it totals the facts of each key, for example of each day;
2. it joins the totals with the keys of each set;
3. it totals each set.

So a fact is read once, however many sets it is in. The totals until each of
1,096 days, of 3 million facts, take 1 statement on the facts and 3 seconds. A
statement for each set took 41 seconds.

This needs a measure that can be added up: a sum, a count, a minimum, a maximum
or an average. These have a statement for each set:

- a distinct count. How long one statement takes depends on the number of
  different values, which Mondrian does not know. With 1,000 values it was
  faster than a statement for each set, or 3 times slower; with values that are
  all different, it was up to 10 times slower;
- a measure that is read through a bridge table;
- a set whose condition has another form than that of the others, for example
  tuples that have an 'all' member here and there.

## A formula that chooses a member

The share of all products is `[Units] / ([Units], [All Products])`.

- **A calculated member** such as `[Product].[Group]` is one product. A formula
  that chooses another product replaces it as a whole, even if it is a set of
  tuples that also have a gender. The share of drinks and food is that of all
  units: 216,537 / 266,773 = 0.8117.
- **A slicer** is on each of its hierarchies. With
  `WHERE {([Drink], [F]), ([Food], [M])}`, all products replace drinks and food,
  and leave women and men. A gender that occurs in several tuples is there once.

A formula may also choose a member that the set depends on. If a calculated
member is `Aggregate(PeriodsToDate([Year], [Time].CurrentMember))`, then
`[Units] / ([Units], [Time].PrevMember)` compares the units of the year to date
with those of the year to the previous month.

## Changes

If you upgrade, these results change:

- `VisualTotals`, and a member whose `SOLVE_ORDER` was above that of a formula,
  added up the formula. A price was the sum of prices.
- `WHERE [Average] * {[OR], [CA]}` added up the averages of both.
- A formula that is a text works, instead of failing with "Could not find an
  aggregator".
- A distinct count over a calculated member was wrong, and is an error.
- `WHERE {[USA], [CA]}` counted California twice, and so did `WHERE` with a
  member that was given twice, or with tuples that overlap. Now each fact counts
  once, as in Analysis Services (MONDRIAN-555). `Aggregate({[USA], [CA]})` still
  counts California twice, as it does there.
- `[Sheri Nowmer].DataMember` had the unique name of `[Sheri Nowmer]`, so a set
  or a slicer with both kept only one of them. `WHERE` with both gave 864.00, the
  salary of the manager alone. Its parent was that of `[Sheri Nowmer]`, and is
  now `[Sheri Nowmer]`.
- An average, a minimum, a maximum and a distinct count of a set read all facts
  of it at once. So an average is that of the facts, and not of the averages of
  the members.
- A set of children is no longer replaced by its parent, which may have more
  facts.
- A role with `rollupPolicy='partial'` totals a parent-child hierarchy for all
  members that it sees, not only for the highest ones.
- Without a closure table, the value of a manager was made of the values of the
  members below her. An average was that of averages. It is now read from the
  facts, as for a set.
- A total that a role does not see (`rollupPolicy='hidden'`) was empty by
  itself, and not known in a set. Now it is not known in both.
- `MaxConstraints` does not limit a distinct count any more. See above for the
  limit of tuples.
- The values of cells are always read with SQL of the Calcite backend. There is no
  fallback: what it can not write is an error that says so. `mondrian.backend` and
  `mondrian.calcite.strict` still apply to the lists of members.

## How it works

`AggregatedSet` is the only place that decides when a set is aggregated. As long
as the context has a formula, the set stands in it as a member of the lowest
solve order. `AggregatedSet.aggregate` then totals a stored measure, and knows
how each aggregator does it.

`FactGroup` is the only place that knows which facts an element has, and whether
an element contains another. It replaces totals by what a role sees of them, and
turns elements into one `FactCondition`: values of columns, and, or. A slicer is
one condition, without the elements that another one contains. A sum that counts
a fact twice has a condition for each time, and adds their values.

`StatementPlan` puts the conditions that have the same columns in one statement,
if the measures can be added up, and `ConditionsWriter` writes it. The rows of
the statement have the ordinal of the condition that they are for.

A cell of single members has the condition of a set of one element. If the
condition gives a column one value, this column is constrained, and one
statement reads many values of it.

A cell request carries any other condition, and so do the segments in the cache,
whose header has its text. `ConditionWriter` writes it in SQL:

- a list of members is `IN`, and a list of tuples is `OR`. On PostgreSQL, the
  keys of tuples are the rows of `VALUES`, and texts are converted to the type of
  their column. Other databases read such a table again for each fact, or have
  not been measured: see `Dialect.looksUpValues`;
- a manager is a subquery on the closure table, `IN (SELECT ...)`, because a join
  would repeat facts;
- alternatives on several tables are outer joins, because a fact may meet one
  without having a row of the table of the other.

An aggregate table is read if it has all columns of the condition and of the
cell. A sum, a count, a minimum and a maximum can be read from it. A distinct
count and an average of several rows can not. For an average, define a sum and a
count, and divide them.
