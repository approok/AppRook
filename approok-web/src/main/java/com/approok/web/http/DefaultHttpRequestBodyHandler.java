package com.approok.web.http;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;

import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.AppRookUUID;

import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.multipart.Attribute;
import io.netty.handler.codec.http.multipart.FileUpload;
import io.netty.handler.codec.http.multipart.MixedFileUpload;
import io.netty.util.CharsetUtil;

/**
 * Collects request body bytes and form data and forwards the populated request at end of input.
 * Multipart uploads are written under the request's configured upload directory.
 */
public class DefaultHttpRequestBodyHandler extends AbstractHttpMessageBodyHandler<HttpRequest> {

	/**
	 * Creates a body handler for one HTTP request.
	 *
	 * @param httpServerRequest request that receives body and upload metadata
	 */
	public DefaultHttpRequestBodyHandler(HttpRequest httpServerRequest) {
		super(httpServerRequest);
	}

	/**
	 * Appends a body chunk to the request. URL-encoded data is also parsed into form entries.
	 *
	 * @param buff received body bytes
	 */
	@Override
	public void handleRequestBody(Buffer buff) {
		if (getRequest().getBody() == null) {
			getRequest().setBody(Buffer.buffer());
		}

		if (getRequest().contentType()!= null && getRequest().contentType().equals(HttpHeaderValues.APPLICATION_X_WWW_FORM_URLENCODED.toString())) {
			if (getRequest().getFormData() == null) {
				getRequest().setFormData(new HashMap<>());
			}
			QueryStringDecoder decoder = new QueryStringDecoder("http://wilabs/?" + buff, CharsetUtil.UTF_8);
			decoder.parameters().entrySet().forEach(c->{
				getRequest().getFormData().put(c.getKey(),Buffer.buffer(c.getValue().get(0)));
			});
		}

		getRequest().getBody().appendBuffer(buff);
	}

	/**
	 * Copies the decoded attribute bytes into the request's form data. Reading advances the
	 * attribute buffer's reader index. Errors are printed to standard error.
	 *
	 * @param data decoded form attribute
	 */
	@Override
	public void handleFormAttr(Attribute data) {
		if (getRequest().getFormData() == null) {
			getRequest().setFormData(new HashMap<>());
		}
		try {
			getRequest().getFormData().put(data.getName(),
					Buffer.buffer(data.getByteBuf().readBytes(data.getByteBuf().readableBytes())));
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/**
	 * Attempts to persist the part under a generated filename and adds metadata to the request.
	 * I/O exceptions are printed. Metadata alone does not establish whether the write succeeded.
	 *
	 * @param fileUpload decoded upload part
	 */
	@Override
	public void handleFileUpload(FileUpload fileUpload) {

		try {

			String systemFileName = AppRookUUID.timeBasedUUID().toString();
			if (!fileUpload.isInMemory()) {

				try {
					Files.move(fileUpload.getFile().toPath(), message.getFileUploadDir().resolve(systemFileName),
							StandardCopyOption.ATOMIC_MOVE);

				} catch (AtomicMoveNotSupportedException | UnsupportedOperationException e) {
					Files.move(fileUpload.getFile().toPath(), message.getFileUploadDir().resolve(systemFileName),
							StandardCopyOption.REPLACE_EXISTING);
				} catch (Exception e) {
					e.printStackTrace();
				}

			} else {
				try {
					MixedFileUpload mixedFileUpload = (MixedFileUpload) fileUpload;
					mixedFileUpload.content().alloc();
					File file = new File(message.getFileUploadDir().resolve(systemFileName).toString());
					FileOutputStream fileOutputStream = new FileOutputStream(file);
					byte[] buff = mixedFileUpload.get();
					fileUpload.getByteBuf().readBytes(buff);
					fileOutputStream.write(buff);
					fileOutputStream.close();
					fileUpload.content().release();
				} catch (Exception e) {
					e.printStackTrace();
				}
			}

			if (message.getHeader("files") == null) {
				message.headers().add("files", new JsonArray().encode());
			}
			JsonArray jsonArrayFiles = new JsonArray(message.getHeader("files").toString());

			JsonObject jsonUplod = new JsonObject();
			jsonUplod.put("fileName", fileUpload.getFilename());
			jsonUplod.put("systemFileName", systemFileName);
			jsonUplod.put("path", message.getFileUploadDir().toString());
			jsonUplod.put("fullPath", message.getFileUploadDir().toString() + "/" + systemFileName);
			jsonUplod.put("name", fileUpload.getFilename());
			jsonUplod.put("size", fileUpload.length());
			jsonUplod.put("contentTransferEncoding", fileUpload.getContentTransferEncoding());
			jsonUplod.put("contentType", fileUpload.getContentType());
			jsonArrayFiles.add(jsonUplod);
			message.headers().set("files", jsonArrayFiles.toString());

		} catch (Exception e2) {
			e2.printStackTrace();
		}

	}

	/** Dispatches the collected request to its socket's request handler. */
	@Override
	public void handleEnd() {
		getRequest().getHttpMessageSocket().handler().handle(getRequest());
	}

}
