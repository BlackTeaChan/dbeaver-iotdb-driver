# dbeaver-iotdb-driver

在 DBeaver 里按存储组浏览 Apache IoTDB 的时间序列。每个存储组下平铺显示完整的相对路径。双击测点即可查看时间和值，时间精确到毫秒。默认沿用 IoTDB 的返回顺序，点击 `Time` 列头可手动排序。

适配器基于官方 JDBC 0.13.4，支持连接本机和远程的 IoTDB 0.12.6、0.13.4，按账号权限查询和写入。

## 1. 构建

准备 JDK 8 或更高版本和 Maven 3.9，在终端执行以下命令。单元测试无需连接数据库。

```sh
git clone https://github.com/BlackTeaChan/dbeaver-iotdb-driver.git
cd dbeaver-iotdb-driver
mvn clean package
```

构建后，把 `target/driver/` 下的**全部 JAR** 一起复制到固定目录，避免下次 `mvn clean` 清理掉 DBeaver 引用的文件。

## 2. 在 DBeaver 中添加驱动

打开 **数据库 → 驱动管理器 → 新建**，使用通用 JDBC 驱动（Generic）。在「库」中选择「添加文件」，选中上一步复制的全部 JAR。在「设置」中填写下表。

| 设置项 | 值 |
| --- | --- |
| 驱动名称 | `IoTDB 树形浏览` |
| 类名 | `local.iotdb.TreeDriver` |
| URL 模板 | `jdbc:iotdb://{host}:{port}/` |
| 默认端口 | `6667` |

要在数据网格中编辑测点，请检查驱动的「高级参数」。只需浏览时，建议使用服务端只读账号。

| 高级参数 | 值 |
| --- | --- |
| Driver cannot modify data（`read-only-data`） | `false` |
| Driver cannot modify meta data（`read-only-meta-data`） | `false` |
| Driver supports indexes（`supports-indexes`） | `true` |
| Driver supports constraints（`supports-table-constraints`） | `true` |
| Driver supports DDL transactions（`supports-ddl-transactions`） | `false` |

**升级已有驱动**时，在「库」中替换旧适配器 JAR，保留官方 JDBC 和依赖。确保只加载一个版本的适配器，核对上表后断开并重新连接，再打开测点页。

## 3. 连接 IoTDB

保存驱动后新建连接，选择 **IoTDB 树形浏览**，填写主机、RPC 端口和 IoTDB 账号密码，点击「测试连接」。也可以直接填写 URL，账号密码单独填写。

| 场景 | URL 示例 |
| --- | --- |
| 本机 | `jdbc:iotdb://127.0.0.1:6667/` |
| 远程 | `jdbc:iotdb://iotdb.example.com:16667/` |

将示例地址换成实际的 IPv4 地址或主机名，端口范围为 1 到 65535。URL 不支持 IPv6 字面量、数据库名称或 `sql_dialect` 等参数。

连接测试中的「服务器」显示当前 IoTDB 实例的版本，「驱动程序」显示 JDBC 版本。连接 0.12.6 时，两行应分别显示 `0.12.6` 和 `0.13.4`。驱动优先读取服务端属性，必要时执行 `SHOW VERSION`，均不可用时显示 `UNKNOWN`。切换本机容器后，请断开并重新连接。

## 4. 浏览数据

展开存储组下的「表」即可看到所有时间序列。每个表名保留存储组之后的全部路径节点，不额外创建 Schema。

```text
root.demo
└── 表
    ├── line.a.meter.volts
    ├── line.b.zone.rack.meter.volts
    └── meter.ready
```

双击 `line.a.meter.volts`，在「数据」页查看 `Time` 和 `volts` 两列。时间按客户端时区显示，例如 `2025-01-02 09:30:00.007`。DBeaver 的「显示 SQL」中可看到存储组和完整相对路径。

```sql
SELECT * FROM `root.demo`.`line.a.meter.volts`
```

驱动将这条预览语句转换为对设备 `root.demo.line.a.meter` 的 `volts` 测点查询。

- 若看不到存储组或预览 SQL 缺少存储组名称，在驱动「高级参数」中将 `omit-catalog`、`omit-single-catalog` 和 `omit-catalog-name` 设为 `false`，重新连接并刷新。
- 自动预览支持由英文字母、汉字、数字和下划线组成的路径节点。连接 0.12.6 时，驱动会自动使用不带反引号的测点名。需要引号的特殊路径可在 SQL 编辑器中用原生 IoTDB 查询读取。

## 5. 写入数据

**同一测点在相同时间戳再次写入会覆盖原值。** 保存前核对目标连接和时间，写入后不能依赖事务回滚。使用 JDBC 编程时，可调用 `Connection.setReadOnly(true)` 拦截写入。

### 在数据网格中编辑

双击单个测点，打开「数据」页。`Time` 是行标识。新增行时填写时间和值，修改已有行时只改测点值，删除行时只删除对应时间点。

| 输入项 | 示例与限制 |
| --- | --- |
| `Time` | `2026-12-29 00:00:00` 或 `2026-12-29 00:00:00.007`，省略毫秒时按 `.000` 处理 |
| `FLOAT`、`DOUBLE` | 支持小数，例如 `123.456` |
| `INT32`、`INT64` | 只接受范围内的整数 |
| `BOOLEAN` | `true` 或 `false` |
| `TEXT` | 输入普通文本。含单引号或反斜杠时请使用原生 SQL |

时间默认使用客户端时区。也可以指定偏移量，如 `2026-12-29 00:00:00.007 GMT+08:00`，或直接输入 Unix 毫秒时间戳。保存后若 DBeaver 显示「已插入 0」，请刷新数据页，按时间戳核对实际写入的值。

### 在 SQL 编辑器中写入

批量操作或处理特殊路径时，请使用原生 IoTDB 语法。以下示例假定测试库中已存在浮点测点 `root.demo.line.a.meter.volts`。写入时使用设备路径和测点名，时间为毫秒时间戳。

```sql
INSERT INTO root.demo.line.a.meter(time,volts) VALUES (1700000000123,220.5);
SELECT volts FROM root.demo.line.a.meter WHERE time = 1700000000123;
```

创建或删除时间序列后，在导航器中刷新存储组。
