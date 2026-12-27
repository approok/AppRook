/**
 * Worker thread creation and Netty-backed scheduling. For a single task, create a thread,
 * start it and join it if the caller needs to wait for completion.
 * {@snippet :
 * import com.approok.core.threading.AppRookRunnable;
 * import com.approok.core.threading.AppRookThreadFactory;
 *
 * var task = new AppRookRunnable<Object>() {
 *     @Override public void run() { System.out.println(getData()); }
 * };
 * Thread worker = new AppRookThreadFactory("report-").newThread(task, "daily");
 * worker.start();
 * worker.join();
 * }
 * The new factory returns {@link com.approok.core.threading.AppRookThread} workers
 * and accepts existing {@link com.approok.core.threading.WiRunnable} tasks.
 * For periodic submission, see {@link com.approok.core.threading.WorkerLoopGroup}.
 */
package com.approok.core.threading;
