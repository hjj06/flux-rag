package com.fluxrag.queue;

public interface TaskQueue {
    void enqueue(String taskId);
}
