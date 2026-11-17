# Brewing potion data contract compile hotfix

## Problem

After the package and brewing potion data contract work, the Paper adapter failed to compile:

```text
non-static method isPotionBottleItem(java.lang.String) cannot be referenced from a static context
```

`normalizeIncomingContainerItemData(...)` is a static helper used by the Paper container update conversion path. It calls `isPotionBottleItem(...)`, which does not depend on plugin instance state and only uses static string normalization.

## Fix

`ServerMeshPaperAdapterPlugin.isPotionBottleItem(String)` is now `private static`.

This keeps behavior unchanged and fixes the static helper boundary introduced by the potion metadata normalization code.
