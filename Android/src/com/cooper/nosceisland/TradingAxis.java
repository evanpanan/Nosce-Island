package com.cooper.nosceisland;

import java.util.Arrays;
import java.util.List;

/** Even candle spacing with reversible timestamp mapping for trend-line endpoints. */
final class TradingAxis {
    private final long[] times;
    private final long step, last;

    TradingAxis(List<MarketData.TrendPoint> bars, long step) {
        this.step = step;
        times = new long[bars.size()];
        for (int i = 0; i < times.length; i++) times[i] = bars.get(i).time;
        last = times[times.length - 1];
    }

    long at(int i) { return last - (times.length - 1L - i) * step; }

    double coordinate(long stamp) {
        if (stamp >= last) return stamp;
        if (stamp <= times[0]) return at(0) + (stamp - times[0]);
        int index = Arrays.binarySearch(times, stamp);
        if (index >= 0) return at(index);
        int i = -index - 2;
        return at(i) + step * ((double) (stamp - times[i]) / (times[i + 1] - times[i]));
    }

    long timestamp(double axis) {
        if (axis >= last) return Math.round(axis);
        if (axis <= at(0)) return times[0] + Math.round(axis - at(0));
        int i = (int) Math.floor((axis - at(0)) / step);
        return times[i] + Math.round((axis - at(i)) / step * (times[i + 1] - times[i]));
    }

    long nearest(double axis) {
        int i = (int) Math.round((axis - at(0)) / step);
        return times[Math.min(times.length - 1, Math.max(0, i))];
    }
}
