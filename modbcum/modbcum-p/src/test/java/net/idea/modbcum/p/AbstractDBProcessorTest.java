package net.idea.modbcum.p;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;

import org.junit.Test;

/**
 * Lifecycle contract for {@link AbstractDBProcessor}, exercised with in-memory
 * {@link Connection} proxies (no database).
 *
 * <p>
 * The behaviour pinned here is what downstream consumers rely on: a processor
 * is a long-lived object that is repeatedly re-pointed at a fresh pooled
 * connection via {@code setConnection()} and released with
 * {@code setConnection(null)}. That call must tolerate a stale or
 * failing-to-close previous connection and must <b>never</b> throw because of
 * it — otherwise a benign cleanup failure of the <i>previous</i> connection
 * would abort the whole re-point even when a valid new connection is in hand.
 */
public class AbstractDBProcessorTest {

    /** A processor told it does not own the connection must never close it. */
    @Test
    public void detachesExternallyOwnedConnectionWithoutClosingIt() throws Exception {
        CountingConnection connection = new CountingConnection();
        TestProcessor processor = new TestProcessor();
        processor.setCloseConnection(false);
        processor.setConnection(connection.proxy());

        processor.close();

        assertNull(processor.getConnection());
        assertEquals(0, connection.closeCalls);
    }

    /** Re-pointing an owned processor closes the previous connection and adopts the new one. */
    @Test
    public void adoptsReplacementAndClosesPreviousOwnedConnection() throws Exception {
        CountingConnection first = new CountingConnection();
        CountingConnection second = new CountingConnection();
        TestProcessor processor = new TestProcessor();
        processor.setConnection(first.proxy());

        Connection secondProxy = second.proxy();
        processor.setConnection(secondProxy);

        assertSame(secondProxy, processor.getConnection());
        assertEquals(1, first.closeCalls);
        assertEquals(0, second.closeCalls);
    }

    /**
     * Regression guard: if the previous owned connection fails to close,
     * {@code setConnection} must swallow the failure and still adopt the
     * replacement. It must not surface the failure as an exception.
     */
    @Test
    public void swallowsPreviousCloseFailureAndAdoptsReplacement() throws Exception {
        FailingConnection first = new FailingConnection();
        CountingConnection second = new CountingConnection();
        TestProcessor processor = new TestProcessor();
        processor.setConnection(first.proxy());

        Connection secondProxy = second.proxy();
        processor.setConnection(secondProxy); // must not throw

        assertSame(secondProxy, processor.getConnection());
        assertEquals(1, first.closeCalls);
    }

    /** close() clears the connection reference even when the driver's close() throws. */
    @Test
    public void closeClearsConnectionEvenWhenCloseFails() throws Exception {
        FailingConnection connection = new FailingConnection();
        TestProcessor processor = new TestProcessor();
        processor.setConnection(connection.proxy());

        try {
            processor.close();
        } catch (SQLException expected) {
        }

        assertNull(processor.getConnection());
        assertEquals(1, connection.closeCalls);
    }

    private static class TestProcessor extends AbstractDBProcessor<Object, Object> {
        private static final long serialVersionUID = 1L;

        @Override
        public Object process(Object target) {
            return target;
        }
    }

    private static class CountingConnection implements InvocationHandler {
        protected int closeCalls;
        protected boolean closed;

        Connection proxy() {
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

    private static class FailingConnection extends CountingConnection {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if ("close".equals(method.getName())) {
                closeCalls++;
                throw new SQLException("close failed");
            }
            return super.invoke(proxy, method, args);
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
