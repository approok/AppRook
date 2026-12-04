package com.wilabs.worker;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Handler;
import com.approok.core.worker.QueueWorker;
import com.approok.core.worker.QueueWorkerExecution;

public class TestQueueWorker {

	static QueueWorker<TestQueueEntry> queueWorker;

	public static void main(String[] args) {
		EventBusApplication application = new EventBusApplication("test", AppRookConfig.defaultConfig());

		application.deploy(h -> {
			queueWorker = QueueWorker.create(application, "TEST", 3, 1000, 1000, true);

			queueWorker.build(hnbdlrBuild -> {
				hnbdlrBuild.setOnExecute(handlerExecute); 
				addEntries(queueWorker, application);
				queueWorker.exucute();

			});
		});

	}

	private static void addEntries(QueueWorker<TestQueueEntry> queueWorker, EventBusApplication application) {

		for (int i = 0; i < 1000; i++) {
			queueWorker.addQueueEntry(new TestQueueEntry("test-" + i));

		}
		

	}

	static int i = 0;
	static Handler<QueueWorkerExecution<TestQueueEntry>> handlerExecute = new Handler<QueueWorkerExecution<TestQueueEntry>>() {

		@Override
		public void handle(QueueWorkerExecution<TestQueueEntry> event) {
			System.out.println(event.getQueueEntry().val + "/" + Thread.currentThread().getId());
			i++;
			System.out.print(i);
			System.out.println(" in p->" + queueWorker.getSize());
			try {
				Thread.currentThread().sleep(10);
				event.release();
			} catch (InterruptedException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}

		}
	};

}
