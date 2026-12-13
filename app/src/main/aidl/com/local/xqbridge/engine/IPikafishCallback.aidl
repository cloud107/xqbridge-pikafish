package com.local.xqbridge.engine;

interface IPikafishCallback {
    void onLine(String line);
    void onFinished(String error);
}
