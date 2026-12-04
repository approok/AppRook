/**
 * Log records and output providers. Attach one or more providers to a logger before
 * emitting application records. An audit logger can use its own providers.
 * {@snippet :
 * import com.approok.core.log.Logger;
 *
 * Logger logger = Logger.create().addConsoleOutputProvider();
 * logger.info("Cache initialized");
 * }
 */
package com.approok.core.log;
