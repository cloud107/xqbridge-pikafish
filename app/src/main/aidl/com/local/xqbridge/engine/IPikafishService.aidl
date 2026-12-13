package com.local.xqbridge.engine;

import com.local.xqbridge.engine.IPikafishCallback;

interface IPikafishService {
    long start(IPikafishCallback callback);
    void command(long session, String cmd);
    void shutdown(long session);
    String getLoadedVariant();
}
