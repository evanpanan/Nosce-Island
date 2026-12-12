package com.cooper.nosceisland;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class WidgetQuoteJob extends JobService {
    private static final int JOB_ID = 0x49534c;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private Future<?> work;

    static void schedule(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(JOB_ID) != null) return;
        scheduler.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(context, WidgetQuoteJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build());
    }

    @Override public boolean onStartJob(JobParameters job) {
        work = WORKER.submit(() -> {
            try {
                MarketData data = new MarketData(this);
                List<String> ids = data.watchlist();
                int count = Math.min(ids.size(), WatchWidget.quoteLimit(this));
                if (count > 0) data.refreshQuotes(ids.subList(0, count));
                WatchWidget.renderAll(this);
            } finally {
                if (!Thread.currentThread().isInterrupted()) jobFinished(job, false);
            }
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters job) {
        if (work != null) work.cancel(true);
        return true;
    }
}
