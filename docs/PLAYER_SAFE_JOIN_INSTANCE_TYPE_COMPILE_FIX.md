# Player safe-join instance type compile fix

`Player#getInstance()` returns Minestom's general `Instance` type, not `InstanceContainer`.

The safe-join message helper now stores the current instance as `Instance` before scheduling the next-tick message. The chunk rewrite paths continue using `InstanceContainer`, where the gateway's dimension instance API guarantees that concrete type.

This fixes the compiler error at `PlayerSafeJoinManager.java:454` without changing safe-join behavior.
