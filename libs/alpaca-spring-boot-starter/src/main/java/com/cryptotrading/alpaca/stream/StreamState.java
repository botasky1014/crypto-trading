package com.cryptotrading.alpaca.stream;

/** Connection state of an Alpaca stream. */
public enum StreamState {
    /** Opening the connection, authenticating, subscribing. */
    CONNECTING,
    /** Authenticated and receiving. */
    CONNECTED,
    /** Not started, stopped, or waiting for the next reconnect attempt. */
    DISCONNECTED
}
