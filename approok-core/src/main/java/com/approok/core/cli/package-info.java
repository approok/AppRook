/**
 * Interactive console for inspecting cluster and cache state. Feed it a running context
 * and start the input loop on a thread that can block for console input.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.core.cli.CommandLineInput;
 *
 * static void runConsole(Context context) {
 *     new CommandLineInput(context).readLine();
 * }
 * }
 */
package com.approok.core.cli;
