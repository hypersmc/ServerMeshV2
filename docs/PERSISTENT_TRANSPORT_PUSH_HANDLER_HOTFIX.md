# Persistent Transport Push Handler Hotfix

After the package structure reorganization, `MeshGatewayServer` moved to
`com.servermesh.gateway.server` while `PersistentTransportServer` stayed in
`com.servermesh.gateway.node`.

`PersistentTransportServer.PushHandler` was still package-private, so Maven
correctly rejected this call from `MeshGatewayServer`:

```java
persistentTransport.setPushHandler((shardId, operation, payload) -> {
    ...
});
```

## Fix

`PersistentTransportServer.PushHandler` is now a public nested functional
interface:

```java
@FunctionalInterface
public interface PushHandler {
    void handle(String shardId, String operation, JsonNode payload);
}
```

This preserves the existing runtime behavior and only fixes the Java package
access boundary introduced by the reorganization.
