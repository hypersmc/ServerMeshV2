# Portal Preview Aperture Mask Compile Hotfix

Fixes a gateway compile error introduced by the aperture mask resend path.

## Problem

`PortalPreviewManager.update(...)` attempted to call:

```java
resendPortalSurfaceMask(player, portal, rangeProgress);
```

but `rangeProgress` was only a local variable inside `buildVolume(...)`, not in scope inside `update(...)`.

## Fix

The throttled mask resend path now recomputes the current preview range progress at the call site:

```java
resendPortalSurfaceMask(player, portal, previewRangeProgressForPlayer(portal, position));
```

This keeps the mask resend behavior without depending on an out-of-scope local variable.
