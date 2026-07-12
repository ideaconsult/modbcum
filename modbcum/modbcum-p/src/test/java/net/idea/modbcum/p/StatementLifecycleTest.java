package net.idea.modbcum.p;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import net.idea.modbcum.i.IQueryObject;
import net.idea.modbcum.i.exceptions.AmbitException;
import net.idea.modbcum.i.query.IQueryUpdate;
import net.idea.modbcum.i.query.QueryParam;
import net.idea.modbcum.p.ora.ORAQueryExecutor;

/**
 * Pins the statement lifecycle of the executors: whatever they prepare, they
 * close, on both the success and the failure path. Because statement caching is
 * disabled ({@code StatementExecutor.setUseCache} is hard-wired to false), an
 * un-closed statement is a leak on any long-lived connection. Uses in-memory
 * JDBC proxies, so it needs no database.
 */
public class StatementLifecycleTest {

    @Test
    public void updateClosesStatementAfterSuccess() throws Exception {
        StatementHandler statement = new StatementHandler();
        UpdateExecutor<IQueryUpdate<Object, Object>> executor = updateExecutor(statement);

        assertEquals(Integer.valueOf(1), executor.process(new UpdateQuery(false)));
        assertEquals(1, statement.closeCalls);
    }

    @Test
    public void updateClosesStatementAfterFailure() throws Exception {
        StatementHandler statement = new StatementHandler();
        statement.executeFailure = new SQLException("update failed");
        UpdateExecutor<IQueryUpdate<Object, Object>> executor = updateExecutor(statement);

        try {
            executor.process(new UpdateQuery(false));
            fail("Expected update failure");
        } catch (ProcessorException expected) {
        }
        assertEquals(1, statement.closeCalls);
    }

    @Test
    public void updateClosesGeneratedKeysAndStatement() throws Exception {
        StatementHandler statement = new StatementHandler();
        UpdateExecutor<IQueryUpdate<Object, Object>> executor = updateExecutor(statement);

        executor.process(new UpdateQuery(true));

        assertEquals(1, statement.closeCalls);
        assertEquals(1, statement.keys.closeCalls);
    }

    @Test
    public void queryClosesPlainStatementAfterFailure() throws Exception {
        StatementHandler statement = new StatementHandler();
        statement.executeFailure = new SQLException("query failed");
        QueryExecutor<IQueryObject<Object>> executor = queryExecutor(new QueryExecutor<IQueryObject<Object>>(),
                statement);

        expectQueryFailure(executor, new RetrievalQuery(null));
        assertEquals(1, statement.closeCalls);
    }

    @Test
    public void queryClosesPreparedStatementAfterFailure() throws Exception {
        StatementHandler statement = new StatementHandler();
        statement.executeFailure = new SQLException("query failed");
        QueryExecutor<IQueryObject<Object>> executor = queryExecutor(new QueryExecutor<IQueryObject<Object>>(),
                statement);

        expectQueryFailure(executor, new RetrievalQuery(Collections.<QueryParam>emptyList()));
        assertEquals(1, statement.closeCalls);
    }

    @Test
    public void oracleQueryClosesPreparedStatementAfterFailure() throws Exception {
        StatementHandler statement = new StatementHandler();
        statement.executeFailure = new SQLException("query failed");
        QueryExecutor<IQueryObject<Object>> executor = queryExecutor(new ORAQueryExecutor<IQueryObject<Object>>(),
                statement);

        expectQueryFailure(executor, new RetrievalQuery(Collections.<QueryParam>emptyList()));
        assertEquals(1, statement.closeCalls);
    }

    private static UpdateExecutor<IQueryUpdate<Object, Object>> updateExecutor(StatementHandler statement)
            throws Exception {
        UpdateExecutor<IQueryUpdate<Object, Object>> executor = new UpdateExecutor<IQueryUpdate<Object, Object>>();
        executor.setCloseConnection(false);
        executor.setConnection(connection(statement));
        return executor;
    }

    private static QueryExecutor<IQueryObject<Object>> queryExecutor(QueryExecutor<IQueryObject<Object>> executor,
            StatementHandler statement) throws Exception {
        executor.setCloseConnection(false);
        executor.setConnection(connection(statement));
        return executor;
    }

    private static void expectQueryFailure(QueryExecutor<IQueryObject<Object>> executor, IQueryObject<Object> query)
            throws Exception {
        try {
            executor.process(query);
            fail("Expected query failure");
        } catch (ProcessorException expected) {
        }
    }

    private static Connection connection(final StatementHandler statement) {
        return proxy(Connection.class, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if ("createStatement".equals(method.getName()))
                    return statement.proxy(Statement.class);
                if ("prepareCall".equals(method.getName()))
                    return statement.proxy(CallableStatement.class);
                if ("prepareStatement".equals(method.getName()))
                    return statement.proxy(PreparedStatement.class);
                return defaultValue(method.getReturnType());
            }
        });
    }

    private static class StatementHandler implements InvocationHandler {
        private int closeCalls;
        private SQLException executeFailure;
        private final ResultSetHandler keys = new ResultSetHandler();

        private <T> T proxy(Class<T> type) {
            return StatementLifecycleTest.proxy(type, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if ("close".equals(method.getName())) {
                closeCalls++;
                return null;
            }
            if ("executeUpdate".equals(method.getName())) {
                if (executeFailure != null)
                    throw executeFailure;
                return 1;
            }
            if ("executeQuery".equals(method.getName())) {
                if (executeFailure != null)
                    throw executeFailure;
                return proxy(ResultSet.class);
            }
            if ("getGeneratedKeys".equals(method.getName()))
                return keys.proxy();
            if ("toString".equals(method.getName()))
                return "statement";
            return defaultValue(method.getReturnType());
        }
    }

    private static class ResultSetHandler implements InvocationHandler {
        private int closeCalls;
        private boolean read;

        private ResultSet proxy() {
            return StatementLifecycleTest.proxy(ResultSet.class, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if ("close".equals(method.getName())) {
                closeCalls++;
                return null;
            }
            if ("next".equals(method.getName())) {
                boolean next = !read;
                read = true;
                return next;
            }
            if ("getInt".equals(method.getName()))
                return 7;
            return defaultValue(method.getReturnType());
        }
    }

    private static class UpdateQuery implements IQueryUpdate<Object, Object> {
        private final boolean returnKeys;

        private UpdateQuery(boolean returnKeys) {
            this.returnKeys = returnKeys;
        }

        @Override
        public String[] getSQL() {
            return new String[] { "update sample set value = 1" };
        }

        @Override
        public List<QueryParam> getParameters(int index) {
            return Collections.emptyList();
        }

        @Override
        public boolean returnKeys(int index) {
            return returnKeys;
        }

        @Override
        public boolean isStoredProcedure() {
            return false;
        }

        @Override
        public Object getObject() {
            return null;
        }

        @Override
        public void setObject(Object object) {
        }

        @Override
        public Object getGroup() {
            return null;
        }

        @Override
        public void setGroup(Object object) {
        }

        @Override
        public void setID(int index, int id) {
            assertTrue(returnKeys);
            assertEquals(7, id);
        }
    }

    private static class RetrievalQuery implements IQueryObject<Object> {
        private static final long serialVersionUID = 1L;
        private final List<QueryParam> parameters;

        private RetrievalQuery(List<QueryParam> parameters) {
            this.parameters = parameters;
        }

        @Override
        public String getSQL() throws AmbitException {
            return "select value from sample";
        }

        @Override
        public List<QueryParam> getParameters() {
            return parameters;
        }

        @Override
        public Integer getId() {
            return null;
        }

        @Override
        public void setId(Integer id) {
        }

        @Override
        public int getPage() {
            return 0;
        }

        @Override
        public void setPage(int page) {
        }

        @Override
        public long getPageSize() {
            return 0;
        }

        @Override
        public void setPageSize(long records) {
        }

        @Override
        public String getKey() {
            return null;
        }

        @Override
        public String getCategory() {
            return null;
        }

        @Override
        public boolean supportsPaging() {
            return true;
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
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
