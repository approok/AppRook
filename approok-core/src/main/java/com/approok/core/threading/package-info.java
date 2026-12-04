/**
 * Worker thread creation and Netty-backed scheduling. For a single task, create a thread,
 * start it and join it if the caller needs to wait for completion.
 * {@snippet :
 * import com.approok.core.threading.WiRunnable;
 * import com.approok.core.threading.WiThreadFactory;
 *
 * var task = new WiRunnable<Object>() {
 *     @Override public void run() { System.out.println(getData()); }
 * };
 * Thread worker = new WiThreadFactory("report-").newThread(task, "daily");
 * worker.start();
 * worker.join();
 * }
 * For periodic submission, see {@link com.approok.core.threading.WorkerLoopGroup}.
 */
package com.approok.core.threading;
