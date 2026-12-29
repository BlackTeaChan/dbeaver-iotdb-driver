package local.iotdb;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Keep proxy identity stable and preserve the JDBC exceptions thrown by the driver. */
final class JdbcProxy {
    private JdbcProxy() {
    }

    static <T> T wrap(Class<T> api, InvocationHandler handler) {
        InvocationHandler proxy = (self, method, args) -> {
            switch (method.getName()) {
                case "equals":
                    return self == args[0];
                case "hashCode":
                    return System.identityHashCode(self);
                default:
                    return handler.invoke(self, method, args);
            }
        };
        return api.cast(Proxy.newProxyInstance(TreeDriver.class.getClassLoader(), new Class<?>[]{api}, proxy));
    }

    static Object call(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
