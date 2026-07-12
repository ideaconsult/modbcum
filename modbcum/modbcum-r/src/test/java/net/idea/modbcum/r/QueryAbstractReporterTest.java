package net.idea.modbcum.r;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.Collections;
import java.util.Iterator;

import org.junit.Test;

import net.idea.modbcum.i.IQueryRetrieval;
import net.idea.modbcum.i.batch.DefaultBatchStatistics;
import net.idea.modbcum.i.batch.IBatchStatistics;
import net.idea.modbcum.p.batch.AbstractBatchProcessor;

/**
 * Cleanup contract for {@link QueryAbstractReporter#process}. The connection is
 * an in-memory proxy and the batch is a stub, so no database is required.
 */
public class QueryAbstractReporterTest {

    /** A failure while writing the header must still release the connection. */
    @Test
    public void headerFailureStillClosesConnection() throws Exception {
        RuntimeException headerFailure = new RuntimeException("header failed");
        TestReporter reporter = new TestReporter();
        reporter.headerFailure = headerFailure;
        CloseHandler connection = new CloseHandler();
        reporter.setConnection(connection.proxy());

        assertProcessFailure(reporter, headerFailure);

        assertNull(reporter.getConnection());
        assertEquals(1, connection.closeCalls);
    }

    /**
     * A failure while writing the footer (e.g. the client aborted the download)
     * must not propagate and must not prevent batch/connection cleanup. This is
     * the leak that motivated wrapping {@code footer()} in the finally block.
     */
    @Test
    public void footerFailureIsSwallowedAndConnectionStillClosed() throws Exception {
        TestReporter reporter = new TestReporter();
        reporter.footerFailure = new RuntimeException("footer failed");
        CloseHandler connection = new CloseHandler();
        reporter.setConnection(connection.proxy());

        StringBuilder result = reporter.process(null); // must not throw

        assertSame(reporter.output, result);
        assertEquals(1, reporter.batch.closeCalls);
        assertNull(reporter.getConnection());
        assertEquals(1, connection.closeCalls);
    }

    private static void assertProcessFailure(TestReporter reporter, Exception expected) throws Exception {
        try {
            reporter.process(null);
            fail("Expected reporter failure");
        } catch (Exception actual) {
            assertSame(expected, actual);
        }
    }

    private static class TestReporter extends QueryAbstractReporter<Object, IQueryRetrieval<Object>, StringBuilder> {
        private static final long serialVersionUID = 1L;
        private final TrackingBatch batch = new TrackingBatch();
        private RuntimeException headerFailure;
        private RuntimeException footerFailure;

        private TestReporter() throws Exception {
            setOutput(new StringBuilder());
        }

        @Override
        public void header(StringBuilder output, IQueryRetrieval<Object> query) {
            if (headerFailure != null)
                throw headerFailure;
        }

        @Override
        public void footer(StringBuilder output, IQueryRetrieval<Object> query) {
            if (footerFailure != null)
                throw footerFailure;
        }

        @Override
        public Object processItem(Object item) {
            return item;
        }

        @Override
        protected AbstractBatchProcessor<IQueryRetrieval<Object>, Object> createBatch(IQueryRetrieval<Object> query) {
            return batch;
        }
    }

    private static class TrackingBatch extends AbstractBatchProcessor<IQueryRetrieval<Object>, Object> {
        private static final long serialVersionUID = 1L;
        private int closeCalls;

        @Override
        public IBatchStatistics process(IQueryRetrieval<Object> target) throws Exception {
            DefaultBatchStatistics stats = new DefaultBatchStatistics();
            stats.setRecords(IBatchStatistics.RECORDS_STATS.RECORDS_READ, 1);
            return stats;
        }

        @Override
        public Iterator<Object> getIterator(IQueryRetrieval<Object> target) {
            return Collections.emptyList().iterator();
        }

        @Override
        public void close() {
            closeCalls++;
        }
    }

    private static class CloseHandler implements InvocationHandler {
        private int closeCalls;
        private boolean closed;

        private Connection proxy() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] { Connection.class }, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("close".equals(name)) {
                closeCalls++;
                closed = true;
                return null;
            }
            if ("isClosed".equals(name))
                return closed;
            if ("toString".equals(name))
                return "connection";
            return defaultValue(method.getReturnType());
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive())
            return null;
        if (Boolean.TYPE.equals(type))
            return false;
        if (Integer.TYPE.equals(type))
            return 0;
        if (Long.TYPE.equals(type))
            return 0L;
        return 0;
    }
}
