# The original engine

`mondrian-4.8.1.34-e30ccec.jar` is the engine as it was at commit `e30ccec`,
before undefined cells were told apart. `mondrian.test.oracle.OriginalEngineTest`
asks it the same questions as the engine under test, in the same JVM.

To build it again:

```
git worktree add ../original e30ccec
cd ../original
mvn package -Dmaven.test.skip=true
```

Why it is a file here and not a dependency: its classes have the names of those
under test. On the class path, one of the two would hide the other. Maven does
not look into this directory, and `OriginalEngine` loads the jar through a class
loader of its own, so neither the build nor the published artifact knows of it.
