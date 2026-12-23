package me.mdabo.breakit;

/** The systems an order depends on, in the order they are called. */
public enum OutsideSystem {
    STOCK, CARD, DELIVERY, RECEIPT;

    /** How a visitor has set a system. */
    public enum Mode { WORKING, SLOW, DOWN }
}
