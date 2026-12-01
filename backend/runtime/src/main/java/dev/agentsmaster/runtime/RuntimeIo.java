package dev.agentsmaster.runtime;

import java.io.InputStream;
import java.io.OutputStream;

/** Runtime-owned pipes, with OS backpressure and no host log file. Task6 owns protocol draining. */
public interface RuntimeIo {
    OutputStream stdin();
    InputStream stdout();
    InputStream stderr();
    /** Unknown pipe implementations cannot certify that host attachment teardown preserved stdout. */
    default boolean outputUntruncated(){return false;}
}
