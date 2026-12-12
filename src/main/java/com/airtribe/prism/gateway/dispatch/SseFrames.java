package com.airtribe.prism.gateway.dispatch;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

import com.airtribe.prism.gateway.provider.StreamHandle;

/** Reads one SSE event, ending at the blank line, without pulling the next event. */
final class SseFrames {

	private SseFrames() {
	}

	static byte[] readFirst(StreamHandle handle) throws IOException {
		ByteArrayOutputStream frame = new ByteArrayOutputStream();
		byte[] one = new byte[1];
		int lineBreaks = 0;
		while (true) {
			int count = handle.read(one, 0, 1);
			if (count < 0) {
				return frame.toByteArray();
			}
			frame.write(one, 0, count);
			if (one[0] == '\n') {
				lineBreaks++;
				if (lineBreaks >= 2) {
					return frame.toByteArray();
				}
			}
			else if (one[0] != '\r') {
				lineBreaks = 0;
			}
		}
	}

}
