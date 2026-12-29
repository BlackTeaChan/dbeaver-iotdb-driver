# dbeaver-iotdb-driver

在 DBeaver 里按存储组浏览 Apache IoTDB 的时间序列。每个存储组下平铺显示完整的相对路径。双击测点即可查看时间和值，时间精确到毫秒。默认沿用 IoTDB 的返回顺序，点击 `Time` 列头可手动排序。

这是基于官方 JDBC 0.13.4 驱动的只读适配器，当前仅接受本机 `127.0.0.1:6667`，支持 IoTDB 0.12.6 和 0.13.4。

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

保存后新建连接，选择 **IoTDB 树形浏览**，使用 `jdbc:iotdb://127.0.0.1:6667/`，填写自己的 IoTDB 用户名和密码并测试连接。URL 无需附加 `sql_dialect` 等参数。建议使用只有查询权限的账号。

连接测试中的「服务器」显示当前 IoTDB 实例的版本，「驱动程序」显示 JDBC 版本。连接 0.12.6 时，两行应分别显示 `0.12.6` 和 `0.13.4`。驱动优先读取服务端属性，必要时执行 `SHOW VERSION`，均不可用时显示 `UNKNOWN`。切换本机容器后，请断开并重新连接。

## 3. 浏览数据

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

- 从旧版升级时，移除驱动库中旧的适配器引用，添加新版 JAR，断开并重新连接，重新打开原来的测点页。
- 若看不到存储组或预览 SQL 缺少存储组名称，在驱动「高级参数」中将 `omit-catalog`、`omit-single-catalog` 和 `omit-catalog-name` 设为 `false`，重新连接并刷新。
- 自动预览支持由英文字母、汉字、数字和下划线组成的路径节点。连接 0.12.6 时，驱动会自动使用不带反引号的测点名。需要引号的特殊路径可在 SQL 编辑器中用原生 IoTDB 查询读取。
