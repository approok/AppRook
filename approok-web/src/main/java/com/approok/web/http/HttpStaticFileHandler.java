package com.approok.web.http;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Pattern;

import org.apache.commons.io.FilenameUtils;

import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.web.HttpUtil;
import com.approok.web.http.route.HttpRoute;
import com.approok.web.http.route.HttpRouteMatcher;
import com.approok.web.http.route.HttpRouter;

import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Serves a file selected by a static route. Processes GET requests and checks conditional requests against the file modification timestamp.
 */
public class HttpStaticFileHandler implements Handler<HttpRoutingContext> {

	private static final Pattern INSECURE_URI = Pattern.compile(".*[<>&\"].*");
	/** HTTP date format. */
	public static final String HTTP_DATE_FORMAT = "EEE, dd MMM yyyy HH:mm:ss zzz";
	/** HTTP date gmt timezone. */
	public static final String HTTP_DATE_GMT_TIMEZONE = "GMT";
	/** HTTP cache seconds. */
	public static final int HTTP_CACHE_SECONDS = 60;

	private final HttpRoute mRoute;
	private final HttpRouter mRouter;

	/**
	 * Creates a HTTP static file handler from the supplied input.
	 *
	 * @param router router for this operation
	 * @param route route for this operation
	 * @return the resulting HTTP static file handler
	 */
	public static HttpStaticFileHandler of(HttpRouter router, HttpRoute route) {
		return new HttpStaticFileHandler(router, route);
	}

	/**
	 * Creates a handler for a static-file route owned by a router.
	 *
	 * @param router router supplying static file settings
	 * @param route static route to serve
	 */
	public HttpStaticFileHandler(HttpRouter router, HttpRoute route) {
		this.mRoute = route;
		this.mRouter = router;
	}

	/**
	 * Resolves and serves the requested file or handles request validation and conditional response status.
	 *
	 * @param ctx current routing context
	 */
	@Override
	public void handle(HttpRoutingContext ctx) {
		try {
			if (!ctx.request().decoderResult().isSuccess()) {
				HttpUtil.endResponse(ctx.response(), HttpResponseStatus.BAD_REQUEST);
				return;
			}

			if (!ctx.request().method().equals(HttpMethod.GET)) {
				HttpUtil.endResponse(ctx.response(), HttpResponseStatus.METHOD_NOT_ALLOWED);
				return;
			}

			final File file = findStaticFile(ctx);
			if (file == null) {
				return;
			}
			// Cache Validation
			String ifModifiedSince = ctx.request().headers().get(HttpHeaderNames.IF_MODIFIED_SINCE);
			if (ifModifiedSince != null && !ifModifiedSince.isEmpty()) {
				SimpleDateFormat dateFormatter = new SimpleDateFormat(HTTP_DATE_FORMAT, Locale.US);
				Date ifModifiedSinceDate = dateFormatter.parse(ifModifiedSince);
				long ifModifiedSinceDateSeconds = ifModifiedSinceDate.getTime() / 1000;
				long fileLastModifiedSeconds = file.lastModified() / 1000;
				if (ifModifiedSinceDateSeconds == fileLastModifiedSeconds) {
					sendNotModified(ctx);
					return;
				}
			}
			setContentTypeHeader(ctx.response(), file);

			try (RandomAccessFile raf = new RandomAccessFile(file, "r"); FileChannel channel = raf.getChannel();)

			{
				io.netty.handler.codec.http.HttpUtil.setContentLength(ctx.response(), raf.getChannel().size());
				setContentTypeHeader(ctx.response(), file);
				setDateAndCacheHeaders(ctx.response(), file);

				long tempSize = 1024*256 > channel.size() ? channel.size() : 1024*256 ;

				tempSize = Math.min(channel.size() , tempSize);
				
				ByteBuffer buffer = null;
				while (raf.getChannel().position() < raf.getChannel().size()) {
					try {  
						buffer = ByteBuffer.allocate((int) Math.min(tempSize, raf.getChannel().size()-raf.getChannel().position()));
						raf.getChannel().read(buffer);
						ctx.response().write(Buffer.buffer(buffer.array()));
						buffer.clear();
					} catch (Exception e) {
						e.printStackTrace();
					}
				
				}
				raf.close();
				buffer.clear();
				System.gc();
				HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK);
			}

		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/**
	 * Sets the content type header for the HTTP Response
	 *
	 * @param response HTTP response
	 * @param file     file to extract content type
	 */
	private static void setContentTypeHeader(HttpServerResponse response, File file) {
		try {
			String contentType = Files.probeContentType(Paths.get(file.getPath()) );
			response.headers().set(HttpHeaderNames.CONTENT_TYPE, contentType==null? HttpHeaderValues.APPLICATION_OCTET_STREAM:contentType);
		} catch (Exception e) {
			response.headers().set(HttpHeaderNames.CONTENT_TYPE, HttpHeaderValues.APPLICATION_OCTET_STREAM);
		}

	}

	/**
	 * Sets the Date and Cache headers for the HTTP Response
	 *
	 * @param response    HTTP response
	 * @param fileToCache file to extract content type
	 */
	private static void setDateAndCacheHeaders(HttpServerResponse response, File fileToCache) {
		SimpleDateFormat dateFormatter = new SimpleDateFormat(HTTP_DATE_FORMAT, Locale.US);
		dateFormatter.setTimeZone(TimeZone.getTimeZone(HTTP_DATE_GMT_TIMEZONE));

		// Date header
		Calendar time = new GregorianCalendar();
		response.headers().set(HttpHeaderNames.DATE, dateFormatter.format(time.getTime()));

		// Add cache headers
		time.add(Calendar.SECOND, HTTP_CACHE_SECONDS);
		response.headers().set(HttpHeaderNames.EXPIRES, dateFormatter.format(time.getTime()));
		response.headers().set(HttpHeaderNames.CACHE_CONTROL, "private, max-age=" + HTTP_CACHE_SECONDS);
		response.headers().set(HttpHeaderNames.LAST_MODIFIED,
				dateFormatter.format(new Date(fileToCache.lastModified())));
	}

	/**
	 * When file timestamp is the same as what the browser is sending up, send a
	 * "304 Not Modified"
	 *
	 * @param ctx Context
	 */
	private void sendNotModified(HttpRoutingContext ctx) {
		setDateHeader(ctx.response());
		HttpUtil.endResponse(ctx.response(), HttpResponseStatus.NOT_MODIFIED);
	}

	/**
	 * Sets the Date header for the HTTP response
	 *
	 * @param response HTTP response
	 */
	private static void setDateHeader(FullHttpResponse response) {
		SimpleDateFormat dateFormatter = new SimpleDateFormat(HTTP_DATE_FORMAT, Locale.US);
		dateFormatter.setTimeZone(TimeZone.getTimeZone(HTTP_DATE_GMT_TIMEZONE));

		Calendar time = new GregorianCalendar();
		response.headers().set(HttpHeaderNames.DATE, dateFormatter.format(time.getTime()));
	}

	private File findStaticFile(HttpRoutingContext ctx) throws Exception {
		if (mRouter.getHttpServer().getConfig().isConfineStaticFilesToRoot()) {
			return findConfinedStaticFile(ctx);
		}
		// Decode the path.
		try {
			String root = mRoute.getPath().getPath();

			String uri = URLDecoder.decode(ctx.request().getURI().getPath(), "UTF-8");
			if (uri.isEmpty() || uri.charAt(0) != '/') {
				return null;
			}

			// Convert file separators.
			uri = uri.replace('/', File.separatorChar);
			root = root.replace('/', File.separatorChar);
			if (uri.contains(File.separator + '.') || uri.contains('.' + File.separator) || uri.charAt(0) == '.'
					|| uri.charAt(uri.length() - 1) == '.' || INSECURE_URI.matcher(uri).matches()) {
				HttpUtil.endResponse(ctx.response(), HttpResponseStatus.FORBIDDEN);
				return null;
			}

			uri = uri.replace(root, "");

			boolean isDir = (Files.exists(mRoute.getPath().getStaticFile().resolve(uri))
					&& Files.isDirectory(mRoute.getPath().getStaticFile().resolve(uri)));

			uri = isDir ? uri + "index.html" : uri;

			String ext = FilenameUtils.getExtension(uri);

			if (!mRouter.getHttpServer().getConfig().getAllowedStaticFileTypes().contains(ext)) {
				HttpUtil.endResponse(ctx.response(), HttpResponseStatus.FORBIDDEN);
				return null;
			}

			Path filePath = mRoute.getPath().getStaticFile()
					.resolve(uri.startsWith(String.valueOf(File.separatorChar)) ? uri.substring(1) : uri);

			if (!Files.exists(filePath)) {
				HttpUtil.endResponse(ctx.response(), HttpResponseStatus.NOT_FOUND);
				return null;
			}

			File file = filePath.toFile();
			if (file.isHidden()) {
				HttpUtil.endResponse(ctx.response(), HttpResponseStatus.NOT_FOUND);
				return null;
			}
			return file;

		} catch (Exception e) {
			System.gc();
			throw e;
		}

	}

	private File findConfinedStaticFile(HttpRoutingContext ctx) {
		String mount = mRoute.getPath().getPath();
		String path = HttpRouteMatcher.path(ctx.request().uri());
		if (!HttpRouteMatcher.within(path, mount)) {
			HttpUtil.endResponse(ctx.response(), HttpResponseStatus.NOT_FOUND);
			return null;
		}

		String suffix = path.substring(mount.equals("/") ? 1 : mount.length());
		String relativeName = suffix.startsWith("/") ? suffix.substring(1) : suffix;
		if (relativeName.startsWith(".") || relativeName.contains("/.")) {
			HttpUtil.endResponse(ctx.response(), HttpResponseStatus.NOT_FOUND);
			return null;
		}
		if (INSECURE_URI.matcher(relativeName).matches()) {
			HttpUtil.endResponse(ctx.response(), HttpResponseStatus.FORBIDDEN);
			return null;
		}

		try {
			Path file = resolveConfinedFile(mRoute.getPath().getStaticFile(), relativeName);
			if (file.toFile().isHidden()) {
				HttpUtil.endResponse(ctx.response(), HttpResponseStatus.NOT_FOUND);
			} else if (!mRouter.getHttpServer().getConfig().getAllowedStaticFileTypes()
					.contains(FilenameUtils.getExtension(file.getFileName().toString()))) {
				HttpUtil.endResponse(ctx.response(), HttpResponseStatus.FORBIDDEN);
			} else {
				return file.toFile();
			}
		} catch (InvalidPathException invalidPath) {
			HttpUtil.endResponse(ctx.response(), HttpResponseStatus.BAD_REQUEST);
		} catch (AccessDeniedException denied) {
			HttpUtil.endResponse(ctx.response(), HttpResponseStatus.FORBIDDEN);
		} catch (IOException missingOrUnreadable) {
			HttpUtil.endResponse(ctx.response(), HttpResponseStatus.NOT_FOUND);
		}
		return null;
	}

	static Path resolveConfinedFile(Path configuredRoot, String relativeName) throws IOException {
		Path root = configuredRoot.toRealPath();
		Path file = realPathWithin(root, root.resolve(relativeName).normalize());
		if (Files.isDirectory(file)) {
			file = realPathWithin(root, file.resolve("index.html"));
		}
		if (!Files.isRegularFile(file)) {
			throw new NoSuchFileException(file.toString());
		}
		return file;
	}

	private static Path realPathWithin(Path root, Path candidate) throws IOException {
		if (!candidate.startsWith(root)) {
			throw new AccessDeniedException(candidate.toString());
		}
		Path real = candidate.toRealPath();
		if (!real.startsWith(root)) {
			throw new AccessDeniedException(candidate.toString());
		}
		for (Path part : root.relativize(real)) {
			if (part.toString().startsWith(".")) {
				throw new NoSuchFileException(candidate.toString());
			}
		}
		return real;
	}

}
