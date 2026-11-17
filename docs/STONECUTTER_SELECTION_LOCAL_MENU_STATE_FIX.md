# Stonecutter selection local menu-state fix

The stonecutter option grid was showing correctly, but selecting an option did not update the
result slot. The previous implementation treated selection as a full Paper workstation evaluation.
That made the result preview depend on an asynchronous round trip and could lose the selected key
behind an already-in-flight input refresh.

This pass changes the model:

- Paper remains authoritative for the option list.
- Paper remains authoritative when the result is taken and input is consumed.
- Selecting an option is handled as local menu state in the gateway.
- The gateway uses the selected Paper-provided `WorkstationRecipeOption` result as the immediate
  preview item.
- The selected recipe key is stored in the session and sent to Paper only when the player takes the
  result.

This matches the vanilla stonecutter shape: selecting a recipe changes preview state, while taking
the result performs the real server-side operation.

## Stale evaluate protection

A stonecutter input refresh can still be in flight when a player clicks an option. To keep that
old response from snapping the output back to the default recipe, the session now remembers a
`locallySelectedRecipeKey`. When a later Paper snapshot arrives, the gateway keeps that local
selection if Paper's current option list still contains it. If the input changes and that recipe
is no longer valid, the local selection is cleared and the Paper-provided default is used again.
