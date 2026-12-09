# Creative personal-inventory cursor ownership (0.2.6.25)

The recording shows the Creative-mode personal inventory tab: an oak trapdoor is created, placed in the inventory, and disappears when picked up. Creative personal inventory uses a client-owned cursor and creative slot writes; a Paper-side empty cursor is not proof that the client cursor is empty.

Gateway now converts backend window-0 full inventory updates into slot-only corrections when the frontend is in Creative mode with neither a Paper-owned nor Gateway-owned container open. The original slot values and state ID are preserved; the client cursor is not overwritten by those updates or standalone backend cursor corrections in that mode. Paper's shadow inventory continues to be updated. Survival and actual open container menus keep the original cursor reconciliation path. No Paper inventory authority or native breaking changes.

The full update can produce up to 46 slot packets, a deliberate correctness-first tradeoff. This changes Gateway's backend inventory relay only; local Minestom-generated inventory updates and mode/menu transition races have not been independently validated. The 0.2.6.23 commit does not directly change the inventory packet bridge; the exact reason the issue first appeared in that build is unconfirmed.

Test: Creative catalogue -> hotbar -> personal inventory tab -> pick up, split, move and swap stacks, pause while carrying an item, then place it down. Check Survival inventory, Creative chest menus, rapid actions, mode changes, and shard handoffs separately. Use disposable items until validated.
