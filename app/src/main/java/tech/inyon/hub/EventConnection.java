package tech.inyon.hub;

/** Both transports deliver the same Hub messages; only one is live at a time. */
interface EventConnection {
    interface Listener {
        void open();
        void text(String text);
        void closed(String reason);
        void signedOut();
    }
    void send(String text);
    void cancel();
}
