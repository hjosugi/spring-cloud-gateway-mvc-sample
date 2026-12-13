package io.github.hjosugi.gateway.wiretap;

import org.apache.tomcat.util.net.NioChannel;
import org.apache.tomcat.util.net.NioEndpoint;
import org.apache.tomcat.util.net.SocketBufferHandler;

/** Tomcat endpoint whose plain-text connections are tapped. */
final class WiretapNioEndpoint extends NioEndpoint {

    private volatile Wiretap wiretap;

    Wiretap wiretap() {
        return wiretap;
    }

    void wiretap(Wiretap wiretap) {
        this.wiretap = wiretap;
    }

    @Override
    protected NioChannel createChannel(SocketBufferHandler buffer) {
        if (isSSLEnabled()) {
            // With TLS the socket carries ciphertext, which a tap at this level cannot make readable.
            return super.createChannel(buffer);
        }
        return new WiretapNioChannel(buffer, this);
    }
}
