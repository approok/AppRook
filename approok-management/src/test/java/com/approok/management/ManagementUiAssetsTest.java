package com.approok.management;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.log.Logger;
import com.approok.web.app.RestAPIApplication;

class ManagementUiAssetsTest {
	private static final String UI_ROOT = "com/approok/app/management-ui/";
	private static final String THEME_ROOT = "com/approok/web/ui-theme/";
	private static final String MISSING_FONT = "space-mono-latin-ext-700-normal.woff2";
	private static final List<String> CONSOLE_FILES = List.of(
			"app.js", "cache-views.js", "cluster-node-views.js", "detail-timeline-view.js",
			"http-server-views.js", "infrastructure-history-view.js", "maintenance-impact-view.js",
			"management-api.js", "management-dom.js", "management-view.js", "mqtt-view.js",
			"node-resource-history-view.js", "node-timeline-view.js", "nodes-inventory.js", "overview-view.js",
			"performance-history-view.js", "queue-consumer-views.js", "stream-view.js", "styles.css",
			"tcp-server-views.js", "telemetry-health-view.js", "traffic-history-view.js", "traffic-view.js",
			"management-theme.js", "management-metrics.js", "node-presentation.js",
			"space-grotesk-latin-wght-normal.woff2", "space-grotesk-latin-ext-wght-normal.woff2",
			"space-mono-latin-400-normal.woff2", "space-mono-latin-ext-400-normal.woff2",
			"space-mono-latin-700-normal.woff2", MISSING_FONT);

	@Test
	void consoleRemainsOptionalWhenItsIndexIsAbsent(@TempDir Path bundle) throws Exception {
		try (var loader = new BundleLoader(bundle)) {
			assertDoesNotThrow(() -> prepare(loader));
		}
	}

	@Test
	void preparesAnIndexWithAllRequiredAssets(@TempDir Path bundle) throws Exception {
		writeConsole(bundle, true);
		try (var loader = new BundleLoader(bundle)) {
			assertDoesNotThrow(() -> prepare(loader));
		}
	}

	@Test
	void rejectsAnIndexWithOneRequiredFontMissing(@TempDir Path bundle) throws Exception {
		writeConsole(bundle, false);
		try (var loader = new BundleLoader(bundle)) {
			var failure = assertThrows(IOException.class, () -> prepare(loader));
			assertTrue(failure.getMessage().contains(MISSING_FONT), failure::getMessage);
		}
	}

	@Test
	void endpointPreparationReportsTheMissingFont(@TempDir Path scratch) throws Exception {
		Path bundle = Files.createDirectory(scratch.resolve("bundle"));
		writeConsole(bundle, false);
		Path userFile = scratch.resolve("admin.wli");
		ManagementUserRepository.createUserFile(userFile, "test-admin", "fixture-management-password".toCharArray());
		try (var loader = new BundleLoader(bundle)) {
			var type = loader.loadClass(ManagementApplication.class.getName());
			var runtime = AppRookConfig.defaultConfig();
			runtime.setContextThreadCount(1);
			runtime.setWorkerThreadCount(1);
			var app = (RestAPIApplication) type.getConstructor(String.class, AppRookConfig.class)
					.newInstance("management-assets", runtime);
			try {
				app.logger(Logger.create());
				Object config = type.getMethod("getManagementConfig").invoke(app);
				config.getClass().getMethod("setUserFile", String.class).invoke(config, userFile.toString());

				var preparation = type.getDeclaredMethod("prepareRoutes", Handler.class);
				preparation.setAccessible(true);
				var completed = new CompletableFuture<AsyncResult<?>>();
				Handler<AsyncResult<?>> onPrepared = completed::complete;
				preparation.invoke(app, onPrepared);

				var result = completed.get(10, TimeUnit.SECONDS);
				assertTrue(result.failed(), "Route preparation accepted a console bundle with one required font missing");
				var failure = assertInstanceOf(IOException.class, result.cause());
				assertTrue(failure.getMessage().contains(MISSING_FONT), failure::getMessage);
			} finally {
				var worker = app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
				var context = app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
				worker.sync();
				context.sync();
			}
		}
	}

	private static void prepare(BundleLoader loader) throws Exception {
		var prepare = loader.loadClass(ManagementUi.class.getName()).getDeclaredMethod("prepare", boolean.class);
		prepare.setAccessible(true);
		try {
			prepare.invoke(null, false);
		} catch (InvocationTargetException failure) {
			if (failure.getCause() instanceof IOException ioFailure) {
				throw ioFailure;
			}
			throw failure;
		}
	}

	private static void writeConsole(Path bundle, boolean includeAllFonts) throws IOException {
		Path ui = Files.createDirectories(bundle.resolve(UI_ROOT));
		Files.writeString(ui.resolve("index.html"), "<!doctype html><title>Management fixture</title>");
		for (String name : CONSOLE_FILES) {
			if (includeAllFonts || !name.equals(MISSING_FONT)) {
				Files.writeString(ui.resolve(name), "fixture");
			}
		}
		Path theme = Files.createDirectories(bundle.resolve(THEME_ROOT));
		Files.writeString(theme.resolve("theme.css"), "fixture");
		Files.writeString(theme.resolve("inter-variable.woff2"), "fixture");
	}

	private static final class BundleLoader extends URLClassLoader {
		BundleLoader(Path bundle) throws IOException {
			super(new URL[] { bundle.toUri().toURL(), ManagementUi.class.getProtectionDomain().getCodeSource().getLocation() },
					ManagementUi.class.getClassLoader());
		}

		@Override
		protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
			// ManagementUi looks up assets through its defining class loader.
			if (!name.startsWith(ManagementUi.class.getPackageName() + ".")) {
				return super.loadClass(name, resolve);
			}
			Class<?> type = findLoadedClass(name);
			if (type == null) {
				type = findClass(name);
			}
			if (resolve) {
				resolveClass(type);
			}
			return type;
		}

		@Override
		public URL getResource(String name) {
			if (name.startsWith(UI_ROOT) || name.startsWith(THEME_ROOT)) {
				return findResource(name);
			}
			return super.getResource(name);
		}
	}
}
