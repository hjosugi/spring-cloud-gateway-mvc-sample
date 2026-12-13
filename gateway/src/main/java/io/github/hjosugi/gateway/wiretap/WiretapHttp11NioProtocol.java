package io.github.hjosugi.gateway.wiretap;

import org.apache.coyote.http11.Http11NioProtocol;

/**
 * HTTP/1.1 connector protocol that uses {@link WiretapNioEndpoint}. Tomcat creates it by class name, so the
 * {@link Wiretap} to report to is handed over afterwards.
 */
public final class WiretapHttp11NioProtocol extends Http11NioProtocol {

    public WiretapHttp11NioProtocol() {
        super(new WiretapNioEndpoint());
    }

    public void wiretap(Wiretap wiretap) {
        ((WiretapNioEndpoint) getEndpoint()).wiretap(wiretap);
    }
}
