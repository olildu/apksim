package dev.apksim;

import android.app.JobSchedulerImpl;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.app.job.JobWorkItem;
import android.util.ArrayMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowJobScheduler;

/**
 * JobSchedulerService's one list of the app's jobs, by namespace (JobScheduler.forNamespace): every context's scheduler
 * sees the same jobs, where Robolectric gives each scheduler object its own.
 *
 * <p>And its cap on an app's jobs. MAX_JOBS_PER_APP is 150, but the service compares the jobs already there with
 * {@code >} before it adds the new one, so an app gets 151; after that every schedule is refused, one that would
 * replace a job of the same id too. Work added to a job whose JobInfo is unchanged is not a new schedule.
 *
 * <p>And the work itself ({@code enqueue}), which Robolectric drops: kept with its job until the job's service dequeues
 * it ({@link BackgroundWork}), through a new schedule of the same id too, as the service hands it on.
 */
@Implements(className = "android.app.JobSchedulerImpl", isInAndroidSdk = false)
public class ShadowSimJobScheduler extends ShadowJobScheduler.ShadowJobSchedulerImpl {
  private static final int MAX_JOBS_PER_APP = 150;
  private static final Map<String, Map<Integer, JobInfo>> JOBS = new LinkedHashMap<>();  // guarded by itself; null: no namespace

  private record JobKey(String namespace, int id) {}

  private static final Map<JobKey, Deque<JobWorkItem>> WORK = new HashMap<>();  // guarded by JOBS
  private static int lastWorkId;  // guarded by JOBS

  @RealObject private JobSchedulerImpl real;

  /** Between tests (SimTestEnvironment.resetState). */
  static void reset() {
    synchronized (JOBS) {
      JOBS.clear();
      WORK.clear();
    }
  }

  /** The next work of the job {@code id} (no namespace), or null. */
  static JobWorkItem dequeue(int id) {
    synchronized (JOBS) {
      Deque<JobWorkItem> work = WORK.get(new JobKey(null, id));
      JobWorkItem next = work == null ? null : work.poll();
      if (next != null) next.bumpDeliveryCount();
      return next;
    }
  }

  /** Takes a job that finished off the list; false if work came for it meanwhile, so it has to run again. */
  static boolean done(JobScheduler js, int id) {
    synchronized (JOBS) {
      Deque<JobWorkItem> work = WORK.get(new JobKey(null, id));
      if (work != null && !work.isEmpty()) return false;
      js.cancel(id);
      return true;
    }
  }

  @Implementation
  @Override
  public int schedule(JobInfo job) {
    synchronized (JOBS) {
      int count = 0;
      for (Map<Integer, JobInfo> m : JOBS.values()) count += m.size();
      if (SystemLimits.ON && count > MAX_JOBS_PER_APP) {
        throw new IllegalStateException("Apps may not schedule more than " + MAX_JOBS_PER_APP + " distinct jobs");
      }
    }
    return add(job);
  }

  /** Robolectric's answer (a test can make jobs fail), and the job in the shared list if it was taken. */
  private int add(JobInfo job) {
    int result = super.schedule(job);
    if (result == JobScheduler.RESULT_SUCCESS) {
      synchronized (JOBS) {
        JOBS.computeIfAbsent(real.getNamespace(), n -> new LinkedHashMap<>()).put(job.getId(), job);
      }
    }
    return result;
  }

  @Implementation
  @Override
  public int enqueue(JobInfo job, JobWorkItem work) {
    synchronized (JOBS) {  // the job is never seen without its work
      JobInfo same = getPendingJob(job.getId());
      int result = job.equals(same) ? add(job) : schedule(job);
      if (result == JobScheduler.RESULT_SUCCESS) {
        work.setWorkId(++lastWorkId);
        WORK.computeIfAbsent(new JobKey(real.getNamespace(), job.getId()), k -> new ArrayDeque<>()).add(work);
      }
      return result;
    }
  }

  @Implementation
  @Override
  public void cancel(int id) {
    super.cancel(id);
    synchronized (JOBS) {
      Map<Integer, JobInfo> mine = JOBS.get(real.getNamespace());
      if (mine != null && mine.remove(id) != null && mine.isEmpty()) JOBS.remove(real.getNamespace());
      WORK.remove(new JobKey(real.getNamespace(), id));
    }
  }

  @Implementation
  @Override
  public void cancelAll() {
    super.cancelAll();
    synchronized (JOBS) {
      JOBS.remove(real.getNamespace());
      WORK.keySet().removeIf(k -> java.util.Objects.equals(k.namespace(), real.getNamespace()));
    }
  }

  @Implementation
  protected void cancelInAllNamespaces() {
    super.cancelAll();
    reset();
  }

  @Implementation
  @Override
  public List<JobInfo> getAllPendingJobs() {
    synchronized (JOBS) {
      Map<Integer, JobInfo> mine = JOBS.get(real.getNamespace());
      return mine == null ? new ArrayList<>() : new ArrayList<>(mine.values());
    }
  }

  @Implementation
  protected Map<String, List<JobInfo>> getPendingJobsInAllNamespaces() {
    Map<String, List<JobInfo>> all = new ArrayMap<>();
    synchronized (JOBS) {
      JOBS.forEach((namespace, jobs) -> all.put(namespace, new ArrayList<>(jobs.values())));
    }
    return all;
  }

  @Implementation
  @Override
  public JobInfo getPendingJob(int id) {
    synchronized (JOBS) {
      Map<Integer, JobInfo> mine = JOBS.get(real.getNamespace());
      return mine == null ? null : mine.get(id);
    }
  }
}
