# Beacon Dedicated Confirm Contract Fix

## Problem

Beacon continued to consume payment without actually committing the selected effect state from the user's perspective.
The previous implementation treated beacon confirmation as the generic workstation `take_result` action, but a beacon has
no result slot. Vanilla beacon confirmation is an atomic menu action:

1. The client sends the selected primary/secondary effects.
2. The server validates the beacon tier and payment item.
3. The server persists the selected effects.
4. Only then is one payment item consumed.

The generic `take_result` path made it too easy for payment consumption to succeed while selected-effect state was missing,
stale, or only transiently present in the GUI.

## Fix

Added a dedicated workstation action:

- `WorkstationActionRequest.ACTION_BEACON_CONFIRM = "beacon_confirm"`

Gateway behavior:

- `ClientSetBeaconEffectPacket` now routes to `beacon_confirm`, not generic `take_result`.
- Queued workstation action priority now treats `beacon_confirm` as a commit action, so it cannot be downgraded into a stale preview refresh while an earlier evaluate request is in flight.
- Gateway-side best-effort player effect application now runs only after `beacon_confirm`, not generic result taking.

Paper behavior:

- Beacon computation now receives a dedicated `confirm` flag derived from `ACTION_BEACON_CONFIRM`.
- Payment is never consumed unless the request includes a non-empty, valid primary effect.
- Payment is never consumed unless the block is still a beacon, the tier is valid, and the payment item is valid.
- Selected effect state is stored in the Paper adapter's per-beacon selection cache after a successful `Beacon#update(...)`.
- The response GUI data is anchored to the validated committed selection and includes `beacon_committed=1` and `beacon_payment_consumed=1`.

## Result

Beacon should now fail closed: no valid selected effect means no payment consumption. This makes the missing/cleared selection
state observable and prevents the old partial-success behavior where the payment slot changed but the beacon effect did not.
