package dev.farview.render;

import java.util.Map;
import java.util.TreeMap;

/** First-fit allocator over one big GPU buffer, with free-block coalescing. Render thread only. */
public final class Arena {
	public static final int ALIGN = 256;

	private final TreeMap<Long, Long> free = new TreeMap<>();
	private long size;
	private long used;
	private long highWater;

	public long size() { return size; }
	public long used() { return used; }
	public long highWater() { return highWater; }
	public int freeBlocks() { return free.size(); }

	/** Grow (or initialise) to a new size; the new tail becomes free space. */
	public void grow(long newSize) {
		if (newSize <= size) return;
		release(size, newSize - size, false);
		size = newSize;
	}

	public static long round(long bytes) {
		return (bytes + ALIGN - 1) & -ALIGN;
	}

	/** @return byte offset, or -1 if no block is large enough */
	public long alloc(long bytes) {
		long need = round(bytes);
		for (Map.Entry<Long, Long> e : free.entrySet()) {
			long off = e.getKey(), len = e.getValue();
			if (len >= need) {
				free.remove(off);
				if (len > need) free.put(off + need, len - need);
				used += need;
				highWater = Math.max(highWater, off + need);
				return off;
			}
		}
		return -1;
	}

	/** Reserve a lower home for the block at offset, or -1 if there is none. The caller copies, then frees the old block. */
	public long lower(long offset, long bytes) {
		long to = alloc(bytes);
		if (to >= 0 && to > offset) { free(to, bytes); return -1; }
		return to;
	}

	public void free(long offset, long bytes) {
		long len = round(bytes);
		used -= len;
		release(offset, len, true);
	}

	private void release(long offset, long len, boolean merge) {
		Map.Entry<Long, Long> prev = free.floorEntry(offset);
		if (prev != null && prev.getKey() + prev.getValue() == offset) {
			offset = prev.getKey();
			len += prev.getValue();
			free.remove(prev.getKey());
		}
		Long nextLen = free.get(offset + len);
		if (nextLen != null) {
			free.remove(offset + len);
			len += nextLen;
		}
		free.put(offset, len);
	}

	public void reset() {
		free.clear();
		used = 0;
		highWater = 0;
		if (size > 0) free.put(0L, size);
	}
}
