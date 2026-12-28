package io.github.jukey17.replayrecorder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;

/** Bytes that several parts of a recording share. Large ones can be compressed at any time, from any thread. */
final class Blob {
	private record Content(byte[] bytes, boolean compressed) {}

	private final int size;
	private volatile Content content;

	Blob(byte[] bytes) {
		size = bytes.length;
		content = new Content(bytes, false);
	}

	int size() {
		return size;
	}

	void compress() {
		Content current = content;
		if (current.compressed) {
			return;
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream(size / 3);
		Deflater deflater = new Deflater(Deflater.BEST_SPEED);
		try (DeflaterOutputStream stream = new DeflaterOutputStream(out, deflater)) {
			stream.write(current.bytes);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		} finally {
			deflater.end();
		}
		if (out.size() < size) {
			content = new Content(out.toByteArray(), true);
		}
	}

	byte[] bytes() {
		Content current = content;
		if (!current.compressed) {
			return current.bytes;
		}
		byte[] result = new byte[size];
		Inflater inflater = new Inflater();
		try {
			inflater.setInput(current.bytes);
			for (int read = 0; read < size; ) {
				int count = inflater.inflate(result, read, size - read);
				if (count == 0) {
					throw new IllegalStateException("incomplete data");
				}
				read += count;
			}
			return result;
		} catch (DataFormatException e) {
			throw new IllegalStateException(e);
		} finally {
			inflater.end();
		}
	}
}
