package ai.alphacompute.alphaphone;

import java.util.Arrays;

/**
 * Bounded thread-safe FIFO ring buffer for 16 kHz mono PCM16 capture frames.
 * Retains up to 15 seconds (480,000 bytes) of pre-ready audio and supports
 * pre-roll tail retention on barge-in without ever dropping recent speech.
 */
final class AlphaVoiceRingBuffer {
 static final int SAMPLE_RATE = 16_000;
 static final int BYTES_PER_SECOND = SAMPLE_RATE * 2;
 static final int DEFAULT_CAPACITY_BYTES = 15 * BYTES_PER_SECOND;
 static final int BARGE_IN_PREROLL_BYTES = (400 * BYTES_PER_SECOND) / 1_000;

 private final byte[] buffer;
 private int head;
 private int size;
 private long droppedBytes;

 AlphaVoiceRingBuffer() {
  this(DEFAULT_CAPACITY_BYTES);
 }

 AlphaVoiceRingBuffer(int capacityBytes) {
  int aligned = Math.max(2, capacityBytes & ~1);
  this.buffer = new byte[aligned];
 }

 synchronized int capacity() {
  return buffer.length;
 }

 synchronized int size() {
  return size;
 }

 synchronized long droppedBytes() {
  return droppedBytes;
 }

 synchronized boolean hasPeakAbove(float floor) {
  int threshold = (int) (floor * 32768f);
  int position = head;
  for (int remaining = size; remaining >= 2; remaining -= 2) {
   int sample = (buffer[position] & 0xff) | (buffer[position + 1] << 8);
   if (Math.abs(sample) > threshold) return true;
   position += 2;
   if (position == buffer.length) position = 0;
  }
  return false;
 }

 synchronized void write(byte[] pcm, int offset, int length) {
  if (pcm == null || length <= 0 || offset < 0 || offset >= pcm.length) return;
  int usable = Math.min(length, pcm.length - offset) & ~1;
  if (usable <= 0) return;
  if (usable >= buffer.length) {
   int skip = (usable - buffer.length) & ~1;
   droppedBytes += size + skip;
   System.arraycopy(pcm, offset + skip, buffer, 0, buffer.length);
   head = 0;
   size = buffer.length;
   return;
  }
  int overflow = size + usable - buffer.length;
  if (overflow > 0) {
   int drop = (overflow + 1) & ~1;
   head = (head + drop) % buffer.length;
   size -= drop;
   droppedBytes += drop;
  }
  int writePos = (head + size) % buffer.length;
  int first = Math.min(usable, buffer.length - writePos);
  System.arraycopy(pcm, offset, buffer, writePos, first);
  int remaining = usable - first;
  if (remaining > 0) {
   System.arraycopy(pcm, offset + first, buffer, 0, remaining);
  }
  size += usable;
 }

 synchronized byte[] peekUpTo(int maxBytes) {
  int aligned = maxBytes & ~1;
  if (size <= 0 || aligned <= 0) return new byte[0];
  int take = Math.min(size, aligned) & ~1;
  if (take <= 0) return new byte[0];
  byte[] out = new byte[take];
  int first = Math.min(take, buffer.length - head);
  System.arraycopy(buffer, head, out, 0, first);
  int remaining = take - first;
  if (remaining > 0) {
   System.arraycopy(buffer, 0, out, first, remaining);
  }
  return out;
 }

 synchronized int consume(int byteCount) {
  int aligned = byteCount & ~1;
  if (size <= 0 || aligned <= 0) return 0;
  int drop = Math.min(size, aligned) & ~1;
  if (drop <= 0) return 0;
  head = (head + drop) % buffer.length;
  size -= drop;
  return drop;
 }

 synchronized byte[] drainUpTo(int maxBytes) {
  byte[] out = peekUpTo(maxBytes);
  if (out.length > 0) {
   consume(out.length);
  }
  return out;
 }

 synchronized byte[] drainAll() {
  return drainUpTo(size);
 }

 synchronized byte[] snapshotTail(int maxTailBytes) {
  int aligned = maxTailBytes & ~1;
  if (size <= 0 || aligned <= 0) return new byte[0];
  int take = Math.min(size, aligned) & ~1;
  if (take <= 0) return new byte[0];
  byte[] out = new byte[take];
  int start = (head + (size - take)) % buffer.length;
  int first = Math.min(take, buffer.length - start);
  System.arraycopy(buffer, start, out, 0, first);
  int remaining = take - first;
  if (remaining > 0) {
   System.arraycopy(buffer, 0, out, first, remaining);
  }
  return out;
 }

 synchronized void retainOnlyTail(int maxTailBytes) {
  byte[] tail = snapshotTail(maxTailBytes);
  clear();
  if (tail.length > 0) {
   write(tail, 0, tail.length);
  }
 }

 synchronized void clear() {
  Arrays.fill(buffer, (byte) 0);
  head = 0;
  size = 0;
 }
}
