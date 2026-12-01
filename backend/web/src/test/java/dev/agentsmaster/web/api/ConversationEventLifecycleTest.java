package dev.agentsmaster.web.api;

import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.RunEventRepository;
import dev.agentsmaster.persistence.TaskRunRepository;
import dev.agentsmaster.web.TrustedActor;
import jakarta.servlet.AsyncEvent;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ConversationEventLifecycleTest {
    private final UUID conversation = UUID.randomUUID();
    private final UUID run = UUID.randomUUID();
    private final UUID firstActor = UUID.randomUUID();
    private final UUID secondActor = UUID.randomUUID();
    private ConversationEventController controller;
    private MockMvc mvc;

    @BeforeEach
    void createController() {
        var conversations = mock(ConversationRepository.class);
        var runs = mock(TaskRunRepository.class);
        var events = mock(RunEventRepository.class);
        when(conversations.find(conversation)).thenReturn(Optional.of(mock(ConversationRepository.Conversation.class)));
        var stored = mock(TaskRunRepository.TaskRun.class);
        when(stored.conversationId()).thenReturn(conversation);
        when(runs.find(run)).thenReturn(Optional.of(stored));
        when(events.listAfter(eq(run), anyLong())).thenReturn(List.of());
        controller = new ConversationEventController(conversations, null, runs, null, events);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @AfterEach
    void closeController() {
        controller.close();
    }

    @Test
    void repeatedServletCallbacksReturnOneSlotToItsActor() throws Exception {
        var departing = open(firstActor, new AtomicBoolean(true), 200);
        open(firstActor, new AtomicBoolean(true), 200);
        open(firstActor, new AtomicBoolean(true), 200);
        open(firstActor, new AtomicBoolean(true), 200);
        open(firstActor, new AtomicBoolean(true), 429);
        open(secondActor, new AtomicBoolean(true), 200);
        assertEquals(5, controller.activeConnections());

        var context = (MockAsyncContext) departing.getRequest().getAsyncContext();
        var outcome = new AsyncEvent(context, context.getRequest(), context.getResponse(), new IOException("Closed by test client"));
        for (var listener : context.getListeners()) {
            listener.onError(outcome);
            listener.onTimeout(outcome);
            listener.onComplete(outcome);
            listener.onComplete(outcome);
        }
        assertEquals(4, controller.activeConnections());
        open(firstActor, new AtomicBoolean(true), 200);
        open(firstActor, new AtomicBoolean(true), 429);
        assertEquals(5, controller.activeConnections());
        controller.close();
        assertEquals(0, controller.activeConnections());
    }

    @Test
    void revokedSessionFinishesPollingAndReturnsItsSlot() throws Exception {
        var valid = new AtomicBoolean(true);
        var stream = open(firstActor, valid, 200);
        assertEquals(1, controller.activeConnections());
        valid.set(false);
        stream.getAsyncResult(2_000);
        assertEquals(0, controller.activeConnections());
    }

    private MvcResult open(UUID actor, AtomicBoolean valid, int expected) throws Exception {
        return mvc.perform(get("/api/conversations/{conversationId}/events", conversation)
                .param("runId", run.toString())
                .accept("text/event-stream")
                .requestAttr(TrustedActor.ACTOR_ATTRIBUTE, actor)
                .requestAttr(TrustedActor.STREAM_SESSION_ATTRIBUTE, new TrustedActor.StreamSession(actor, valid::get)))
            .andExpect(status().is(expected)).andReturn();
    }
}
