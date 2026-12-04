package com.approok.web.http;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.approok.core.buffer.Buffer;

import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.multipart.InterfaceHttpData;
import io.netty.handler.codec.http.multipart.InterfaceHttpPostRequestDecoder;

class HttpRequestCleanupTest {

	@Test
	void cleanupPostDecoderReleasesDecoderWithoutClearingRequestData() {
		HttpRequest request = new HttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/upload", true);
		RecordingPostRequestDecoder decoder = new RecordingPostRequestDecoder();
		Map<String, Buffer> formData = new HashMap<>();
		formData.put("customerId", Buffer.buffer("customer-1"));
		request.mPostDecoder = decoder;
		request.setFormData(formData);

		request.cleanupPostDecoder();

		assertTrue(decoder.destroyed);
		assertNull(request.mPostDecoder);
		assertSame(formData, request.getFormData());
		assertFalse(request.getFormData().isEmpty());
	}

	private static class RecordingPostRequestDecoder implements InterfaceHttpPostRequestDecoder {
		private boolean destroyed;

		@Override
		public boolean isMultipart() {
			return true;
		}

		@Override
		public void setDiscardThreshold(int discardThreshold) {
		}

		@Override
		public int getDiscardThreshold() {
			return 0;
		}

		@Override
		public List<InterfaceHttpData> getBodyHttpDatas() {
			return Collections.emptyList();
		}

		@Override
		public List<InterfaceHttpData> getBodyHttpDatas(String name) {
			return Collections.emptyList();
		}

		@Override
		public InterfaceHttpData getBodyHttpData(String name) {
			return null;
		}

		@Override
		public InterfaceHttpPostRequestDecoder offer(HttpContent content) {
			return this;
		}

		@Override
		public boolean hasNext() {
			return false;
		}

		@Override
		public InterfaceHttpData next() {
			return null;
		}

		@Override
		public InterfaceHttpData currentPartialHttpData() {
			return null;
		}

		@Override
		public void destroy() {
			destroyed = true;
		}

		@Override
		public void cleanFiles() {
		}

		@Override
		public void removeHttpDataFromClean(InterfaceHttpData data) {
		}
	}
}
