package com.cooper.nosceisland;

final class OverlayPriceMovement {
    private double price;
    private long receivedAt;
    private int direction;

    int direction() { return direction; }

    int update(double nextPrice, long nextReceivedAt) {
        if (nextReceivedAt <= receivedAt) return direction;
        if (receivedAt != 0 && nextPrice != price) direction = Double.compare(nextPrice, price);
        price = nextPrice;
        receivedAt = nextReceivedAt;
        return direction;
    }
}
