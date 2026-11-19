package org.glassfish.grizzly.http2;

import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.fail;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.glassfish.grizzly.Connection;
import org.glassfish.grizzly.filterchain.DefaultFilterChain;
import org.glassfish.grizzly.filterchain.Filter;
import org.glassfish.grizzly.filterchain.FilterChain;
import org.glassfish.grizzly.filterchain.FilterChainContext;
import org.glassfish.grizzly.http2.frames.ErrorCode;
import org.glassfish.grizzly.memory.ByteBufferManager;
import org.glassfish.grizzly.memory.MemoryManager;
import org.junit.Before;
import org.junit.Test;

import static org.mockito.Mockito.*;

/**
 * Test {@link Http2Session}
 * @author Sven Diedrichsen (sven.diedrichsen@gmail.com)
 * @since 26.05.18
 */
public class Http2SessionTest {

    private Http2Configuration configuration =
            Http2Configuration.builder()
                .cleanPercentage(1.0f)
                .streamsHighWaterMark(0.01f)
                .maxConcurrentStreams(150)
                .initialWindowSize(2).build();

    private Http2Session session;

    @Before
    public void setUp() {
        FilterChain filterChain = newFilterChain();
        Connection<?> connection = newConnectionMock(filterChain);
        session = new Http2Session(
            connection,
            true,
            new Http2ServerFilter(configuration)
        );
        session.setupFilterChains(
            newFilterChainContext(filterChain, connection),
            false
        );
    }

    private FilterChainContext newFilterChainContext(FilterChain filterChain, Connection<?> connection) {
        FilterChainContext context = FilterChainContext.create(connection);
        context.getInternalContext().setProcessor(filterChain);
        context.setFilterIdx(0);
        context.setEndIdx(-1);
        return context;
    }

    private FilterChain newFilterChain() {
        FilterChain filterChain = new DefaultFilterChain();
        filterChain.add(mock(Filter.class));
        return filterChain;
    }

    private Connection<?> newConnectionMock(FilterChain filterChain) {
        Connection<?> connection = mock(Connection.class);
        MemoryManager memoryManager = new ByteBufferManager();
        doReturn(filterChain).when(connection).getProcessor();
        doReturn(memoryManager).when(connection).getMemoryManager();
        return connection;
    }

    @Test
    public void testTerminateClosedStreams() {
        Http2Stream stream = mock(Http2Stream.class);
        doReturn(true).when(stream).isClosed();
        session.registerStream(1, stream);
        session.registerStream(2, stream);
        session.registerStream(3, stream);

        session.terminate(ErrorCode.INTERNAL_ERROR, "Test");

        verify(stream, times(3)).closedRemotely();
    }

    @Test
    public void testCtorInitializesLocalMaxConcurrentStreams() {
        assertThat("Http2Sessions LocalMaxConcurrentStreams supposed to be taken from configuration.", session.getLocalMaxConcurrentStreams(), is(150));
    }

    @Test
    public void testCtorInitializesLocalStreamWindowSize() {
        assertThat("Http2Sessions LocalStreamWindowSize supposed to be taken from configuration.", session.getLocalStreamWindowSize(), is(2));
    }

    @Test
    public void testServerSessionEnforcesResetBudget() throws Exception {
        final Http2Session serverSession = new Http2Session(newConnectionMock(newFilterChain()), true,
                new Http2ServerFilter(resetBudgetOfTwo()));

        serverSession.onPeerCausedReset();
        serverSession.onPeerCausedReset();
        try {
            serverSession.onPeerCausedReset();
            fail("The third reset exceeds a budget of two that is never refilled.");
        } catch (Http2SessionException e) {
            assertThat(e.getErrorCode(), is(ErrorCode.ENHANCE_YOUR_CALM));
        }
    }

    /**
     * The reset budget applies to server sessions only.
     */
    @Test
    public void testClientSessionIgnoresResetBudget() throws Exception {
        final Http2Session clientSession = new Http2Session(newConnectionMock(newFilterChain()), false,
                new Http2ClientFilter(resetBudgetOfTwo()));

        for (int i = 0; i < 100; i++) {
            clientSession.onPeerCausedReset();
        }
    }

    /**
     * However often a connection exceeds its limits, it is logged once.
     */
    @Test
    public void testExceededLimitIsLoggedOnce() throws Exception {
        final Http2Session serverSession = new Http2Session(newConnectionMock(newFilterChain()), true,
                new Http2ServerFilter(resetBudgetOfTwo()));
        final List<LogRecord> records = new CopyOnWriteArrayList<>();
        final Handler handler = new Handler() {
            @Override
            public void publish(final LogRecord record) {
                if (record.getLevel() == Level.INFO) {
                    records.add(record);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        final Logger logger = Logger.getLogger(Http2Session.class.getName());
        logger.addHandler(handler);
        try {
            serverSession.onPeerCausedReset();
            serverSession.onPeerCausedReset();
            for (int i = 0; i < 3; i++) {
                try {
                    serverSession.onPeerCausedReset();
                    fail("The budget of two is used up.");
                } catch (Http2SessionException e) {
                    assertThat(e.getErrorCode(), is(ErrorCode.ENHANCE_YOUR_CALM));
                }
            }
            assertThat(serverSession.limitExceeded("Too many CONTINUATION frames in a header block.").getErrorCode(), is(ErrorCode.ENHANCE_YOUR_CALM));

            assertThat("INFO records", records.size(), is(1));
            assertThat(records.get(0).getParameters()[1], is((Object) "Too many stream resets."));
        } finally {
            logger.removeHandler(handler);
        }
    }

    private static Http2Configuration resetBudgetOfTwo() {
        return Http2Configuration.builder().maxResetBurst(2).maxResetsPerSecond(0).build();
    }

}
