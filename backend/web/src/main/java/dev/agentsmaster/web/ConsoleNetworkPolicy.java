package dev.agentsmaster.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.*;

/** One configured public authority; forwarding headers are never inputs to this decision. */
public final class ConsoleNetworkPolicy {
    private final String origin,host;
    private final int port;
    private final boolean secureCookie;

    public ConsoleNetworkPolicy(String origin,String mode,String bindAddress,boolean containerNetwork) {
        if(!"local".equals(mode)&&!"remote".equals(mode))throw new IllegalArgumentException("agentsmaster.auth.mode must be local or remote");
        URI uri=exactOrigin(origin);
        secureCookie="https".equals(uri.getScheme());
        if(!secureCookie&&(!"local".equals(mode)||!"http".equals(uri.getScheme())||!loopback(uri.getHost())))
            throw new IllegalArgumentException("Remote console origin requires HTTPS; local HTTP requires an exact loopback origin");
        if("local".equals(mode)&&!loopback(bindAddress)&&
                !(containerNetwork&&Set.of("0.0.0.0","::","[::]").contains(bindAddress)))
            throw new IllegalArgumentException("Local mode requires loopback server.address; explicit agentsmaster.auth.container-network=true permits only container wildcard binding (publish gateway on host loopback)");
        this.origin=origin;host=uri.getHost();port=effectivePort(uri);
    }

    public boolean secureCookie(){return secureCookie;}
    public boolean matchesOrigin(String supplied){return origin.equals(supplied);}

    public boolean matchesHost(HttpServletRequest request) {
        Enumeration<String> headers=request.getHeaders("Host");
        if(headers==null||!headers.hasMoreElements())return false;
        String authority=headers.nextElement();if(headers.hasMoreElements())return false;
        try {
            URI supplied=exactOrigin((secureCookie?"https":"http")+"://"+authority);
            return host.equalsIgnoreCase(supplied.getHost())&&port==effectivePort(supplied);
        } catch(IllegalArgumentException e){return false;}
    }

    private static URI exactOrigin(String value) {
        if(value==null)throw new IllegalArgumentException("Exact console origin required");
        URI uri=URI.create(value);
        if(!"http".equals(uri.getScheme())&&!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getRawAuthority()==null||
                uri.getRawAuthority().endsWith(":")||uri.getRawAuthority().contains("%")||uri.getUserInfo()!=null||
                uri.getRawPath()!=null&&!uri.getRawPath().isEmpty()||uri.getRawQuery()!=null||uri.getRawFragment()!=null||
                uri.getPort()==0||uri.getPort()>65535)
            throw new IllegalArgumentException("Exact console origin with a valid host and port required");
        return uri;
    }

    private static int effectivePort(URI uri){return uri.getPort()<0?("https".equals(uri.getScheme())?443:80):uri.getPort();}
    private static boolean loopback(String host){return host!=null&&Set.of("localhost","127.0.0.1","::1","[::1]").contains(host);}
}
