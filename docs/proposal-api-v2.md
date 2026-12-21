# 提案：查詢 DSL v2，評估現成函式庫後自行打造

狀態：草案，待部門決定 §7 的問題。日期：2026-12-21。

## 1. 結論

建議**不改用現成函式庫，在現有核心上做 v2**。介面借用 jOOQ、Querydsl、MyBatis Dynamic SQL 的長處，Oracle 與 JDBI 的防護則全部保留。

理由：

- **不用 ORM 這個前提下，能用的只剩三套 SQL 建構器**（§2）。三套各有一項硬傷：
  - jOOQ：Oracle 只有付費版支援。
  - Querydsl：產生的 `ESCAPE '\'` 交給 JDBI 執行時會出錯，實驗已重現（§4）。
  - MyBatis Dynamic SQL：`LIKE` 不跳脫使用者輸入，實驗已重現（§4）。
- **現有核心已經解決這些坑**：`ESCAPE CHR(92)`、拒絕 `""`、空 `IN` 不回傳任何資料、`IN` 超過 1000 筆自動切段、只 join 卻沒過濾的表會報錯。要改的只有介面，核心不必重寫。
- **維持「一個可複製的資料夾、只依賴 JDBI」的定位**，不增加授權或依賴成本。

## 2. 前提：不用 ORM

ORM 會追蹤實體狀態，負責 lazy loading、dirty checking 和自動 flush。SQL 建構器只產生 SQL 和參數，怎麼執行、怎麼對應結果由呼叫端決定。部門不用 ORM，所以只考慮後者。

| 函式庫 | 類型 | 是否列入 |
|---|---|---|
| Hibernate / JPA | ORM | 否 |
| Komapper | 自稱 ORM（有實體對應與自己的執行層） | 否 |
| Ktorm | SQL DSL 加實體 API，有自己的 `Database` 與執行層 | 否：無法單獨只用 DSL 部分接 JDBI |
| Exposed | DSL 與 DAO 兩套 API，DAO 是輕量 ORM；DSL 綁定 Exposed 自己的 transaction | 否：同上 |
| **jOOQ** | SQL 建構器（加 code generation） | 是 |
| **Querydsl SQL**（OpenFeign fork） | SQL 建構器 | 是 |
| **MyBatis Dynamic SQL** | SQL 建構器（只產生 SQL 和參數） | 是 |
| 現有 DSL | SQL 建構器 | 基準 |

## 3. 三套候選比較

| | jOOQ | Querydsl SQL 7.x | MyBatis Dynamic SQL 2.0.0 | 現有 DSL |
|---|---|---|---|---|
| Oracle 授權 | **付費**：開源版不支援 Oracle；Express / Professional / Enterprise 依每位開發者每年計費，第三方列表為 €99–€799，**正式價格請到官網確認** | Apache 2.0 | Apache 2.0 | 自有 |
| 型別安全 | 最高（從 schema 產生程式碼） | 高（通常產生程式碼，可手寫但冗長） | 高 | 中：投影、ON、排序都是字串 |
| null 自動跳過 | 沒有，要自己 `if` 或 `noCondition()` | 有：`where(...)` 會忽略 `null` 條件 | 有：`isEqualToWhenPresent` 等，名稱明確 | 有：所有運算子隱含跳過 |
| 交給 JDBI 執行 | 可以（`getSQL()` 加 `getBindValues()`），但會失去 jOOQ 的取值功能 | 位置參數 `?`；**兩個 LIKE 時 JDBI 解析錯誤**（§4） | **可以**：`:p1` 具名參數，直接 `bindMap` | 原生支援 |
| LIKE 跳脫 | 有 | 有，但用 `'\'`（JDBI 會出錯） | **沒有**，要自己跳脫 | 有，用 `CHR(92)` |
| Oracle 分頁 | 依 dialect | `ROWNUM` 外包子查詢（舊寫法） | `FETCH FIRST`，可 `offset` | `FETCH FIRST` |
| GROUP BY / UNION / CTE | 全部支援 | 大部分支援 | GROUP BY、UNION 支援 | 不支援 |
| 結果取值 | `fetch(FIELD)` 有型別 | `Tuple.get(expr)` 有型別 | 透過 MyBatis 或 Spring 對應 | 手寫 `rs.getXxx("name")` |
| 維護狀態 | 活躍（3.21，2026-11） | 社群 fork，2025–2026 持續發版 | 活躍（2.0.0，2026-03） | 自有 |

## 4. 實驗結果

程式碼在 [`proposal-spike/`](proposal-spike/)。執行方式：在該資料夾執行 `mvn compile`，再用 `java` 執行 `SpikeKt`；設定 `JDBC_URL`、`JDBC_USER`、`JDBC_PASSWORD` 時連到 Oracle，沒設定時用 H2 的 Oracle 模式。

**在 Oracle 23 Free（`gvenzl/oracle-free:23-slim-faststart`，ojdbc11 23.26.4，JDBI 3.54）和 H2 上都跑過，結果相同。**

1. **MyBatis Dynamic SQL 能接 JDBI。** 用 `RenderingStrategies.SPRING_NAMED_PARAMETER` 產生 `:p1, :p2…`，直接 `handle.createQuery(sql).bindMap(params)` 就能執行。null 條件確實會跳過。
2. **MyBatis 的 LIKE 不跳脫萬用字元。** 搜尋 `a_c` 會比對到 `abc`，搜尋 `50%` 會送出 `%50%%`。使用者輸入必須自己跳脫。
3. **MyBatis 的 ORDER BY 會省略表別名**：輸出 `order by id DESC`，不是 `t.id`。join 兩張都有 `id` 欄位的表時要特別注意。
4. **Querydsl 加 JDBI 遇到兩個 LIKE 會失敗。** 實際錯誤如下：
   ```
   UnableToCreateStatementException: Superfluous positional param at (0 based) position 6
   ... like ? escape '\' and lower(t.STATUS) like ? escape '' and ...
   ```
   JDBI 把 `'\'` 當成跳脫引號，吃掉了一個參數，第二個 `'\'` 也被改成 `''`。這正是 RATIONALE 裡說的 bug。如果改用 Querydsl 自己的執行層（取 `handle.connection`），就不會遇到這個問題。
5. **Querydsl 的 Oracle 分頁**輸出 `select * from (...) where rownum <= ?`。

## 5. 各家值得借的長處

| 來源 | 長處 | v2 怎麼用 |
|---|---|---|
| jOOQ | 運算子掛在欄位上（`T.ID.eq(x)`）；`fetch(FIELD)` 有型別；`seek()` keyset 分頁 | 欄位用 infix 運算子；`row[t.title]`；`seekAfter(...)` |
| Querydsl | `where(...)` 忽略 `null` 的寫法很直覺 | 可選條件區塊 |
| MyBatis Dynamic SQL | null 跳過與否寫在名稱上；可以 `offset`；`:pN` 具名參數 | 必要條件和可選條件分開（§6.3）；`offset` |
| 現有 DSL | Oracle 與 JDBI 的防護 | 全部保留（§6.10） |

## 6. v2 API 草案

以下是方向，不是最終簽名。

### 6.1 表定義：去掉樣板

```kotlin
class TicketsTable(alias: String) : Table("tickets", alias) {
    val id = column<Long>("id")
    val ownerId = column<Long>("owner_id")
    val status = column<Status>("status")   // enum：用 JDBI 預設的名稱對應來 bind 和讀取
    val title = column<String>("title")
    val code = column<String>("code", write = { it.padEnd(5) })   // CHAR 欄位仍可自訂轉換
}
private val t = TicketsTable("t")
private val p = PeopleTable("p")
```

`column` 是 reified 函式，會記下 Kotlin 型別。讀取時交給 JDBI 已註冊的 `ColumnMapper` 處理。

### 6.2 查詢

```kotlin
val query = select(t.id, t.title, t.status).from(t) {
    leftJoinIfUsed(p) { p.id eq t.ownerId }        // where、投影或排序用到 p 才輸出
    where { t.tenantId eq tenant }                 // 必要條件：不接受 null（編譯期檢查）
    optional {                                     // 可選條件：null 或空白就跳過
        t.status eq criteria.status
        t.title containsIgnoreCase criteria.title  // 自動跳脫，ESCAPE CHR(92)
        p.team eq criteria.team
        t.ownerId isIn criteria.owners             // null 跳過；空集合不回傳任何資料
        whenPresent(criteria.tag) { tag ->
            exists(g) { g.ticketId eq t.id; g.name eq tag }   // 有型別的 EXISTS
        }
    }
    orderBy(t.createdAt.desc(), t.id.desc())
    seekAfter(cursor?.createdAt, cursor?.id)       // keyset，方向跟著 orderBy
    limit(21)
}

val rows: List<Ticket> = query.list(handle) { row -> Ticket(row[t.id], row[t.title], row[t.status]) }
val titles: List<String> = query.list(handle, t.title)
val total: Long = query.count(handle)
```

- `leftJoinIfUsed` 只提供 left join 版本。對 N:1 關係來說，用不到時省略 left join 不會改變結果；省略 inner join 則可能改變結果。這樣就不用再把 `if` 條件和 where 條件對齊。
- 投影輸出成 `t.id AS t_id`，讓 `row[...]` 不受欄位同名影響。讀取沒選到的欄位會拋出明確的錯誤。
- `count(handle)` 是獨立的方法，不會再發生 `bindTo` 和 `bindCountTo` 配錯。有 `GROUP BY` 或 `DISTINCT` 時，會自動改成 `SELECT COUNT(*) FROM (...)`。

### 6.3 必要條件和可選條件分開

現在所有運算子都會隱含跳過 `null`。對搜尋頁很方便，但如果像 `ownerId eq currentUser` 這種**權限條件**拿到 `null`，條件會靜悄悄消失，結果變成顯示全部資料。v2 分成兩個區塊：

- `where { }`：運算子參數型別是 `T`，傳 `T?` 會編譯失敗。
- `optional { }`：參數型別是 `T?`，`null` 跳過；字串空白也跳過。

兩個區塊之間用 `AND` 連接。兩者內部都可以用 `or { }`、`and { }`、`not { }`。

### 6.4 運算子

- 比較：`eq ne gt gte lt lte`、`between(a, b)`（任一端為 null 就只套用另一端）
- 欄位對欄位：`t.a eq u.b`
- 集合：`isIn`、`notIn`（保留 1000 筆切段與空集合語意）
- null 判斷：`t.x.isNull()`、`t.x.isNotNull()`
- 字串：`startsWith`、`contains`、`endsWith`，各有 `IgnoreCase` 版本（兩邊都套 `UPPER()`；需要 function-based index）
- 子查詢：`exists(table) { ... }`、`notExists`
- 原生條件：`raw("... ${bind(x)}")`，保留作為逃生口

### 6.5 排序與分頁

```kotlin
private val sortable = sortFields("created" to t.createdAt, "title" to t.title, tieBreaker = t.id)
orderBy(sortable.parse(request.sort))   // "title,-created"；未知欄位拋錯；自動補上 tieBreaker
offset(40); limit(20)                   // offset 必須搭配 orderBy
```

取代現在的 `OrderSort` enum。排序欄位仍然必須來自白名單，所以不會有 SQL injection。

### 6.6 彙總

```kotlin
select(c.region, count(), sum(o.total)).from(o) {
    join(c) { c.id eq o.customerId }
    optional { o.createdAt gte from }
    groupBy(c.region)
    having { count() gt 10 }
}
```

彙總運算式放在 `where` 裡會在建構時就報錯，不必等到 Oracle 回 ORA-00934。

### 6.7 寫入（待決定是否納入）

```kotlin
update(t) {
    set(t.status, Status.CLOSED)
    setIfPresent(t.note, note)              // 部分更新（patch）
    setRaw(t.version, "${t.version} + 1")
    where { t.id eq id; t.version eq version }
}.execute(handle)                           // 回傳影響列數，方便做樂觀鎖
```

沒有 `where` 時拒絕執行，除非明確呼叫 `allRows()`。`delete`、單筆 `insert` 同理。`MERGE` 不做。

### 6.8 繼續手寫 SQL 的部分

CTE、`UNION`、`CONNECT BY`、`PIVOT`、`FOR UPDATE SKIP LOCKED`、LOB 串流：繼續寫 JDBI SQL，可以搭配 `WhereClause` 嵌入動態條件（現有功能保留）。

### 6.9 SQL 保持可讀

`toSql()` 依然輸出一行一個子句的可讀 SQL，方便貼到 SQL Developer 看執行計畫。這是我們比 jOOQ 和 Querydsl 好的地方，要保留。

### 6.10 必須保留的防護

- `ESCAPE CHR(92)`；拒絕原生 SQL 裡的 `\'`
- 拒絕 `""`（Oracle 會把它當成 `NULL`）
- 空 `IN` 不回傳任何資料；空 `NOT IN` 不過濾；超過 1000 筆自動切段
- 過濾或排序用到沒 join 的表時拋錯
- 一個 statement 只放一個 DSL 物件；`__qb_` 是保留字
- 原生 SQL 放進括號，避免 `OR` 擴大查詢範圍
- detekt 與 ArchUnit 規則跟著新 API 更新

## 7. 待部門決定

1. **null 語意**：照 §6.3 拆成 `where` 和 `optional`（建議），還是維持現在全部隱含跳過？
2. **結果讀取**：要用 `row[t.title]` 加 JDBI mapper（建議），還是維持手寫 `ResultSet`？
3. **寫入**：v2 要不要納入 `update`、`delete`、`insert`（§6.7）？
4. **表定義**：維持手寫（建議，維持零依賴），還是要從 Oracle schema 產生？

## 8. 遷移與工作量

- 新 API 放在新 package（例如 `persistence.query.dsl2`），與 v1 並存，repository 逐一遷移，最後再移除 v1。
- 規模粗估：現在的核心約 380 行。v2 在 §7 都照建議且包含寫入的情況下，估計約 1,000–1,500 行，再加上同等規模的測試。這是依功能清單推估，不是量出來的數字。
- 驗證沿用現有做法：golden SQL 測試不需要資料庫；每個運算子和小型組合都在 Oracle 23 上實際跑過。

## 參考來源

- jOOQ 版本與授權：[Choose your jOOQ Edition](https://www.jooq.org/download/)、[價格方案](https://www.jooq.org/download/price-plans)、[Licensing FAQ](https://www.jooq.org/licensing)、[jOOQ 當成 SQL 建構器使用](https://www.jooq.org/doc/3.12/manual/getting-started/use-cases/jooq-as-a-standalone-sql-builder/)
- Querydsl：[OpenFeign/querydsl releases](https://github.com/OpenFeign/querydsl/releases)、[Maven Central querydsl-sql](https://central.sonatype.com/artifact/io.github.openfeign.querydsl/querydsl-sql)
- MyBatis Dynamic SQL：[Kotlin Support](https://mybatis.org/mybatis-dynamic-sql/docs/kotlinOverview.html)、[Change Log](https://mybatis.org/mybatis-dynamic-sql/docs/CHANGELOG.html)
- Exposed：[Exposed 1.0 發布](https://blog.jetbrains.com/kotlin/2026/01/exposed-1-0-is-now-available/)、[OracleDialect API](https://jetbrains.github.io/Exposed/api/exposed-core/org.jetbrains.exposed.sql.vendors/-oracle-dialect/index.html)
- Komapper：[GitHub](https://github.com/komapper/komapper)、[komapper-dialect-oracle](https://central.sonatype.com/artifact/org.komapper/komapper-dialect-oracle/)
- Ktorm：[v4.2.0 release](https://newreleases.io/project/github/kotlin-orm/ktorm/release/v4.2.0)
