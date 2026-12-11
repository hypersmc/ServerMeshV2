# Fence gate direction reconciliation (0.2.6.21)

Live testing revealed that opening a fence gate from one side looked correct, but opening from the opposite side briefly swung it in the predicted direction before reverting. Unlike an ordinary trapdoor, a fence gate can change its facing on opening.

The Paper adapter previously used a generic Openable toggle, preserving the old facing. Gate interactions now compute the facing from the current gate state and the player's interaction yaw, before applying the open flag and publishing the existing compact authoritative state. Opening from the opposite direction reverses facing; opening from the same or a perpendicular direction and closing preserve facing. Other properties (including powered and in_wall) are preserved. No new delay, packets, or prediction protocol changes.

Regression tests cover all cardinal directions and alternating-side opening/closing. Live test: place gates on both axes, walk around and open from each side, close from each side, rapidly alternate interactions, and verify another player sees the same final state. Deploy matching Gateway and Paper adapter JARs. No configuration change. Portal interaction uses its existing mapped yaw, but portal visuals and redstone behavior still need separate live validation.
