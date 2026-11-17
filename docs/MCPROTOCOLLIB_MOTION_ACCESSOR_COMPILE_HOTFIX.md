# MCProtocolLib motion accessor compile hotfix

Version: `0.2.1.1`

ServerMesh v0.2.1 was written against a newer MCProtocolLib source shape where
`ClientboundSetEntityMotionPacket` exposes one vector-valued `movement` field.
The project itself intentionally depends on MCProtocolLib `1.21.7-1`, where that
packet instead exposes three scalar fields:

- `motionX`
- `motionY`
- `motionZ`

The gateway velocity relay now calls `getMotionX()`, `getMotionY()`, and
`getMotionZ()` and keeps the existing conversion from protocol blocks per tick
to Minestom blocks per second.

No gateway route, shard overlap, Paper adapter, or gameplay behavior was changed
by this hotfix.
