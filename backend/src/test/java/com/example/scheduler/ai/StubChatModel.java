package com.example.scheduler.ai;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * A {@link ChatModel} that never opens a socket.
 *
 * <p>Every AI test in this package runs against this. It is scripted with a
 * queue of replies -- a string to return, or an exception to throw -- so a test
 * can assert on the second call as easily as the first, which is what the retry
 * and circuit-breaker cases need.
 *
 * <p>It also records the {@link ChatRequest}s it was given, so the prompt-injection
 * test can assert what was actually sent: the operator's text in its own user
 * message, and a system message the request could not have edited.
 */
class StubChatModel implements ChatModel {

    private final Deque<Supplier<String>> script = new ArrayDeque<>();
    private final List<ChatRequest> requests = new ArrayList<>();
    private final CountDownLatch neverCompletes = new CountDownLatch(1);

    private boolean hang;
    private int calls;

    /** Queues a reply, returned verbatim as the assistant message. */
    StubChatModel replying(String text) {
        script.add(() -> text);
        return this;
    }

    /** Queues a failure. */
    StubChatModel failingWith(RuntimeException ex) {
        script.add(() -> {
            throw ex;
        });
        return this;
    }

    /** Every call blocks until the test's timeout fires. Models the transport wedging. */
    StubChatModel thatHangs() {
        this.hang = true;
        return this;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        calls++;
        requests.add(request);
        if (hang) {
            try {
                // Bounded so a broken test cannot wedge the build; far longer than
                // any timeout under test.
                neverCompletes.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        // The last scripted reply repeats, so a test only scripts the calls it cares about.
        Supplier<String> next = script.size() > 1 ? script.poll() : script.peek();
        if (next == null) {
            throw new IllegalStateException("StubChatModel was called with an empty script");
        }
        return ChatResponse.builder().aiMessage(AiMessage.from(next.get())).build();
    }

    int calls() {
        return calls;
    }

    List<ChatMessage> lastMessages() {
        return requests.get(requests.size() - 1).messages();
    }
}
