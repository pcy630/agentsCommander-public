package dev.agentsmaster.persistence.uqueued;
/** Explicit boundary failures; never converted to a successful replay or execution. */
public final class CurrentExecutionFailure extends RuntimeException {
    private final int status;
    public CurrentExecutionFailure(int status,String reason){super(reason);this.status=status;}
    public int status(){return status;}
}
