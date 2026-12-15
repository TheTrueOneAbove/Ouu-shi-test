package dev.farview.work;

import dev.farview.FarView;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Small priority thread pool for LOD work. Lower priority value runs first. Threads run at low OS priority
 * and back off while the game is struggling to hold its frame time (important on phones, where sustained
 * all-core load causes thermal throttling and frame drops).
 */
public final class Workers {
	private record Task(double priority, long seq, Runnable run) implements Comparable<Task> {
		@Override
		public int compareTo(Task o) {
			int c = Double.compare(priority, o.priority);
			return c != 0 ? c : Long.compare(seq, o.seq);
		}
	}

	private final PriorityBlockingQueue<Task> queue = new PriorityBlockingQueue<>();
	private final AtomicLong seq = new AtomicLong();
	private final AtomicInteger active = new AtomicInteger();
	private final Thread[] threads;
	private volatile boolean running = true;

	public Workers(int count) {
		threads = new Thread[count];
		for (int i = 0; i < count; i++) {
			Thread t = new Thread(this::loop, "FarView Worker " + i);
			t.setDaemon(true);
			t.setPriority(Thread.MIN_PRIORITY + 1);
			threads[i] = t;
			t.start();
		}
	}

	public void submit(double priority, Runnable r) {
		if (running) queue.add(new Task(priority, seq.incrementAndGet(), r));
	}

	public int queued() { return queue.size(); }
	public int active() { return active.get(); }
	public int threads() { return threads.length; }

	public void clear() { queue.clear(); }

	private void loop() {
		while (running) {
			try {
				Task t = queue.poll(250, TimeUnit.MILLISECONDS);
				if (t == null) continue;
				throttle();
				active.incrementAndGet();
				try {
					t.run.run();
				} catch (Throwable e) {
					FarView.LOG.error("LOD task failed", e);
				} finally {
					active.decrementAndGet();
				}
			} catch (InterruptedException e) {
				return;
			}
		}
	}

	private static void throttle() throws InterruptedException {
		int limit = FarView.config().rThrottleMs;
		if (limit <= 0) return;
		// Short back-off while frame time is over budget (capped at 40 ms so loading never stalls completely).
		for (int i = 0; i < 10 && FarView.frameTimeMs() > limit; i++) Thread.sleep(4);
	}

	public void shutdown() {
		running = false;
		queue.clear();
		for (Thread t : threads) t.interrupt();
	}
}
