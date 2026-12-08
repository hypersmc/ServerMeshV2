package com.servermesh.paper.block;

/** Door hinge selection mirrors vanilla's side-obstruction/adjacent-door/cursor priority. */
final class PlacementHinge {
    static boolean right(int facingX, int facingZ, int leftSolid, int rightSolid,
                         boolean leftDoor, boolean rightDoor, float cursorX, float cursorZ) {
        int obstruction = rightSolid - leftSolid;
        if ((leftDoor && !rightDoor) || obstruction > 0) return true;
        if ((rightDoor && !leftDoor) || obstruction < 0) return false;
        return (facingX < 0 && cursorZ < .5f) || (facingX > 0 && cursorZ > .5f)
                || (facingZ < 0 && cursorX > .5f) || (facingZ > 0 && cursorX < .5f);
    }
}
