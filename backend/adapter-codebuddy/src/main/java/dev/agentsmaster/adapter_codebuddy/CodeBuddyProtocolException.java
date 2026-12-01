package dev.agentsmaster.adapter_codebuddy;

/** A JSON-RPC error frame from the agent. An error is always a failure, never a success. */
public final class CodeBuddyProtocolException extends RuntimeException {
    private final int code;
    private final String rpcMessage;
    private final String category;
    public CodeBuddyProtocolException(int code,String rpcMessage,String category){
        super(rpcMessage);
        this.code=code;this.rpcMessage=rpcMessage;this.category=category;
    }
    public int code(){return code;}
    public String rpcMessage(){return rpcMessage;}
    /** {@code error.data.category} when present, otherwise {@code null}. */
    public String category(){return category;}
}
