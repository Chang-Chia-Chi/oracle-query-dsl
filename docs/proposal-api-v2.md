# 提案：查詢 DSL v2，評估現成函式庫後自行打造

狀態：已實作，程式在 `app/src/main/kotlin/persistence/sql/`，用法見該資料夾的 README。日期：2026-12-21。

實作與本草案的差異：查詢的入口是 `selectFrom(t) { }`（草案寫 `select(t).from(t)`）；投影標籤和欄位名不同時輸出 `expr AS "label"`（加引號，避免 Oracle 轉成大寫後對不上）。

## 1. 結論

建議**不改用現成函式庫，在現有核心上做 v2**。介面借用 jOOQ、Querydsl、MyBatis Dynamic SQL 的長處，Oracle 與 JDBI 的防護則全部保留。

理由：

- **不用 ORM 這個前提下，能用的只剩三套 SQL 建構器**（§2）。三套各有一項硬傷：
  - jOOQ：Oracle 只有付費版支援。
  - Querydsl：產生的 `ESCAPE '\'` 交給 JDBI 執行時會出錯，實驗已重現（§4）。
  - MyBatis Dynamic SQL：`LIKE` 不跳脫使用者輸入，實驗已重現（§4）。
- **現有核心已經解決這些坑**：`ESCAPE CHR(92)`、拒絕 `""`、空 `IN` 不回傳任何資料、`IN` 超過 1000 筆自動切段、只 join 卻沒過濾的表會報錯。要改的只有介面，核心不必重寫。
- **維持「一個可複製的資料夾」的定位**，不增加授權成本。依賴從 `jdbi3-core` 增加為 JDBI 官方的 `jdbi3-kotlin` 和 `kotlin-reflect`（§6.1）。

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

### 6.1 表定義：data class 當資料列，表定義從它推導（已決定）

```kotlin
data class Ticket(
    val id: Long,
    val ownerId: Long,                       // 預設對應 owner_id（camelCase 轉 snake_case）
    val status: Status,                      // enum：JDBI 預設依名稱 bind 和讀取
    @ColumnName("ttl") val title: String,    // 名稱不同時用 JDBI 自己的 annotation，不是 ORM
    val note: String?,
)

class TicketsTable(alias: String) : Table<Ticket>("tickets", alias) {
    val id = col(Ticket::id)                 // 名稱和型別都從 data class 推導
    val ownerId = col(Ticket::ownerId)
    val status = col(Ticket::status)
    val title = col(Ticket::title)
    val note = col(Ticket::note)
    val tenantId = column<Long>("tenant_id") // 只用來過濾、不在 data class 裡的欄位
}
private val t = TicketsTable("t")
```

- 表定義**不是** data class：data class 的 `equals`、`copy` 是給值用的，放在表定義上會變成漏洞（RATIONALE 記錄的 `o.id.copy(alias = "c")`）。這和 Exposed、Ktorm、MyBatis Dynamic SQL 的做法一致。
- 查詢結果用 JDBI 官方的 `KotlinMapper` 對應回 data class。投影的標籤依「目標 data class 的屬性」產生，只選部分欄位時才輸出 `t.ttl AS title`。
- 新增依賴 `jdbi3-kotlin`（約 64 KB）和 `kotlin-reflect`（約 3.8 MB）；`kotlin-reflect` 的版本要固定成和 Kotlin 一致。
- 「表定義漏了 data class 的欄位」只能在執行時發現，所以要加一個測試掃過所有表定義，讓它在 CI 失敗。

**已驗證**（[`proposal-spike-table/`](proposal-spike-table/)，Oracle 23 與 H2）：
- camelCase 轉換、`@ColumnName`、enum、可為 null 欄位、只用來過濾的欄位、部分欄位加 join 都對應正確。Oracle 回傳大寫標籤，`KotlinMapper` 不分大小寫，沒有問題。
- 常見型別都能讀寫：`NUMBER(1)` ↔ `Boolean`、`DATE` ↔ `LocalDate`、`TIMESTAMP` ↔ `LocalDateTime`（保留微秒）、`NUMBER(10)` ↔ `Int`。
- 編譯期擋下：欄位型別不符、`t.ownerId eq "1"`、在表定義裡用別的 data class 的屬性。
- 建 query 時擋下：表定義漏欄位、投影湊不齊目標 data class、投影標籤重複。

### 6.2 查詢

```kotlin
val query = selectFrom(t) {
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

val rows: List<Ticket> = query.list(handle)        // 直接對應回 data class
val titles: List<String> = query.list(handle, t.title)

// 只選部分欄位或 join 的結果：另外定義小的 data class
data class TicketWithTeam(val id: Long, val title: String, val team: String)
val withTeam = selectInto<TicketWithTeam>(t.id, t.title, p.team).from(t) { join(p) { p.id eq t.ownerId } }
val total: Long = query.count(handle)
```

- `leftJoinIfUsed` 只提供 left join 版本。對 N:1 關係來說，用不到時省略 left join 不會改變結果；省略 inner join 則可能改變結果。這樣就不用再把 `if` 條件和 where 條件對齊。
- 投影的標籤依目標 data class 的屬性產生（§6.1）。兩個欄位標籤相同（例如 `t.id` 和 `p.id`）時，建 query 就拋錯。
- `count(handle)` 是獨立的方法，不會再發生 `bindTo` 和 `bindCountTo` 配錯。有 `GROUP BY` 或 `DISTINCT` 時，會自動改成 `SELECT COUNT(*) FROM (...)`。

### 6.3 必要條件和可選條件分開（已決定）

現在所有運算子都會隱含跳過 `null`。對搜尋頁很方便，但如果像 `ownerId eq currentUser` 這種**權限條件**拿到 `null`，條件會靜悄悄消失，結果變成顯示全部資料。v2 分成兩個區塊：

- `where { }`：運算子參數型別是 `T`，傳 `T?` 會編譯失敗。
- `optional { }`：參數型別是 `T?`，`null` 跳過；字串空白也跳過。

兩個區塊之間用 `AND` 連接。兩者內部都可以用 `or { }`、`and { }`、`not { }`。

型別設計：

```kotlin
// 欄位型別一律非 null；data class 屬性可否為 null 另外記錄
protected fun <T : Any> col(property: KProperty1<R, T>): Col<T>
@JvmName("colNullable") protected fun <T : Any> col(property: KProperty1<R, T?>): Col<T>

class WhereScope    { infix fun <T : Any> Col<T>.eq(value: T)  { ... } }   // 必要
class OptionalScope { infix fun <T : Any> Col<T>.eq(value: T?) { ... } }   // null 跳過
```

- 兩個 scope 都標上 `@DslMarker`，所以 `optional { }` 不能寫在 `where { }` 裡面，反過來也一樣。
- **不能用 `Col<out T?>` 來支援可為 null 的欄位。** 實驗中這樣寫時，`t.ownerId eq "1"` 竟然能編譯，因為 Kotlin 會把 `T` 推成 `Any`。改成「欄位型別一律非 null」後，型別檢查才恢復。
- Java 方法回傳的平台型別（例如 `System.getProperty`）編譯器看不出會是 null。傳進 `where` 時，Kotlin 會在呼叫端自動做 null 檢查，直接拋 `NullPointerException`，不會讓條件消失。

**已驗證**（[`proposal-spike-table/`](proposal-spike-table/)，`Scopes.kt` 和 `NegScopes.kt.txt`）：
- 正確寫法可以編譯並輸出預期的條件。
- 以下四種錯誤寫法都編譯失敗：
  - 在 `where` 傳可為 null 的值
  - 可為 null 的欄位在 `where` 傳可為 null 的值
  - 把 `optional` 寫在 `where` 裡
  - 型別不符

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

### 6.7 寫入（已決定納入）

```kotlin
// INSERT：直接寫入 data class；identity 欄位排除，回傳產生的 id
val id: Long = insert(a, Account(0, "alice", Money.of("10.5"), note = null, version = 1)) {
    exclude(a.id)
    set(a.tenantId, tenant)                 // 不在 data class 裡的欄位
}.executeReturning(handle, a.id)

insertAll(a, accounts) { exclude(a.id); set(a.tenantId, tenant) }.execute(handle)   // 一個 JDBC batch

// UPDATE：部分更新與樂觀鎖
update(a) {
    set(a.balance, Money.of("20"))          // 一定更新
    setIfPresent(a.note, note)              // null 表示「沒傳」，不更新
    setNull(a.note)                         // 明確清成 NULL；欄位不可為 null 時拋錯
    setRaw(a.version, "${a.version} + 1")   // 可信任的 SQL 文字，例如 SYSTIMESTAMP
    where { a.id eq id; a.version eq version }
}.executeOne(handle)                        // 影響列數不是 1 就拋錯：樂觀鎖衝突

// DELETE
delete(a) { where { a.id eq id } }.execute(handle)
```

規則：
- **`update`、`delete` 至少要有一個 `where { }`（必要條件）。** 只有 `optional { }` 的條件全部跳過時，會變成整張表都更新，所以 `optional` 不算數。真的要全表更新，要明確呼叫 `allRows()`。
- **沒有任何欄位要更新時拋錯**（例如所有 `setIfPresent` 都拿到 null）。呼叫端可以先檢查 `isEmpty`。不送一句空的 SQL、回傳 0，是為了不和「樂觀鎖衝突」混淆。
- **同一個欄位設兩次就拋錯。**
- **寫入一樣拒絕 `""`**：Oracle 會把 `''` 存成 `NULL`，非 null 的 `String` 屬性存進去後就讀不回來。
- `MERGE` 不做，用手寫 SQL。

**已驗證**（[`proposal-spike-table/`](proposal-spike-table/) 的 `Write.kt`、`WriteDemo.kt`，Oracle 23 與 H2）：

| 情境 | 結果 |
|---|---|
| insert 排除 identity 欄位，回傳產生的 id | 回傳 `1` |
| `insertAll` 兩筆 | `[1, 1]` |
| `UPDATE accounts a SET a.balance = …, a.version = a.version + 1 WHERE a.id = … AND a.version = …` | Oracle 接受帶別名的 SET，影響 1 列 |
| 同一個 update 再跑一次（版本已過期） | `Expected 1 row on accounts a, changed 0` |
| `setNull` 可為 null 的欄位 | 影響 1 列 |
| `setNull` 不可為 null 的欄位 | 建 statement 時就拋 `a.name is not nullable` |
| 沒有 `where`；或只有全部跳過的 `optional` | 都拋 `No required filter … Add where { } or call allRows()` |
| 沒有欄位要更新 | 拋 `Nothing to set` |
| insert `name = ""` | 拋 `"" given for a.name` |
| 手寫 SQL 直接寫入 `''` | Oracle 存成 NULL，證明這個檢查有必要 |
| Money 寫入後讀回 | `Money(amount=20.00)` |

**實驗抓到的問題：null 必須帶 SQL 型別綁定。** JDBI 綁定沒有型別的 `null` 時用 `Types.OTHER`，Oracle 驅動直接拒絕（`ORA-17004: Invalid column type: 1111`）；**H2 卻接受**，所以只在 H2 上測不會發現。v2 的每個欄位都記住自己的 Kotlin 型別，綁定時一律用 `bindByType`。現有 v1 不受影響，因為 v1 從不綁定 null。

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
- 一律依欄位型別綁定（`bindByType`），null 才有 SQL 型別（§6.7）
- detekt 與 ArchUnit 規則跟著新 API 更新

### 6.11 金額：`Money` 值類別（已決定）

Oracle 的 `NUMBER(12,2)` 不保存小數位數：寫入 `12.50`，讀回 `12.5`。Java 的 `BigDecimal.equals` 會比較小數位數，所以 data class 比較、`Set`、`distinct()`、「新舊值不同才更新」都可能把相同金額判成不同。這個問題現有 v1 也有（`Order.total`）。

```kotlin
@JvmInline
value class Money private constructor(val amount: BigDecimal) : Comparable<Money> {
    override fun compareTo(other: Money) = amount.compareTo(other.amount)
    companion object {
        /** 第三位小數直接拋錯，不靜悄悄四捨五入。 */
        fun of(amount: BigDecimal) = Money(amount.setScale(2, RoundingMode.UNNECESSARY))
    }
}
data class Payment(val id: Long, val amount: Money, val fee: Money?)
```

- 對 JDBI 註冊一次讀取（`ColumnMapper`）和綁定（`ArgumentFactory`），約 10 行，放進 v2 的標準配備。
- 小數位數不是 2 的欄位（匯率、單價）另外定義型別。
- 不要在 `Money` 上覆寫 `toString`：Kotlin 2.4.20 在「值類別覆寫 `toString` 又放進字串樣板」時，編譯器會發生內部錯誤（實驗中遇到）。

**已驗證**（Oracle 23）：讀回 `Money(amount=12.50)`，data class 比較為 `true`；`fee` 為 null 時讀成 null；`amount eq Money.of("12.5")` 可查到資料；`Money.of("1.005")` 拋 `ArithmeticException`。

## 7. 部門決定

1. ~~**null 語意**~~：**已決定**，拆成 `where` 和 `optional`（§6.3）。
2. ~~**結果讀取**~~：**隨第 4 項決定**，用 `KotlinMapper` 對應回 data class，不再手寫 `ResultSet`（§6.1）。
3. ~~**寫入**~~：**已決定**，納入 `insert`、`insertAll`、`update`、`delete`（§6.7）。
4. ~~**表定義**~~：**已決定**，data class 當資料列、表定義從它推導（§6.1）。
5. ~~**金額**~~：**已決定**，用 `Money` 值類別（§6.11）。

## 8. 遷移與工作量

- 新 API 放在新 package `persistence.sql`，與 v1 並存，repository 逐一遷移，最後再移除 v1。
- 規模粗估：現在的核心約 380 行。依 §7 的決定（含寫入），v2 估計約 1,000–1,500 行，再加上同等規模的測試。這是依功能清單推估，不是量出來的數字；實驗中的框架程式（Mini.kt、Write.kt、Scopes.kt 共 271 行，未含彙總、排序、分頁、大部分運算子）只能當作下限參考。實作後實際量到：v2 共 710 行程式碼（不含空行和註解，檔案總長 1,152 行），ArchUnit 測試把上限定在 900 行。
- 現有 v1 的 `Order.total` 也受 §6.11 的問題影響，遷移時一併改成 `Money`。（已完成：`OrderRepository` 改用 v2，`Order.total` 改成 `Money`。`Money` 放在獨立的 `money` package，不依賴任何框架，domain 可以直接用；`persistence.sql.installSqlDsl()` 負責讓 JDBI 讀寫它。ArchUnit 規則確保 `money` 只依賴 JDK 和 Kotlin。）
- 驗證沿用現有做法：golden SQL 測試不需要資料庫；每個運算子和小型組合都在 Oracle 23 上實際跑過。**不能只用 H2 測**：§6.7 的 null 綁定問題 H2 不會出現。

## 參考來源

- jOOQ 版本與授權：[Choose your jOOQ Edition](https://www.jooq.org/download/)、[價格方案](https://www.jooq.org/download/price-plans)、[Licensing FAQ](https://www.jooq.org/licensing)、[jOOQ 當成 SQL 建構器使用](https://www.jooq.org/doc/3.12/manual/getting-started/use-cases/jooq-as-a-standalone-sql-builder/)
- Querydsl：[OpenFeign/querydsl releases](https://github.com/OpenFeign/querydsl/releases)、[Maven Central querydsl-sql](https://central.sonatype.com/artifact/io.github.openfeign.querydsl/querydsl-sql)
- MyBatis Dynamic SQL：[Kotlin Support](https://mybatis.org/mybatis-dynamic-sql/docs/kotlinOverview.html)、[Change Log](https://mybatis.org/mybatis-dynamic-sql/docs/CHANGELOG.html)
- Exposed：[Exposed 1.0 發布](https://blog.jetbrains.com/kotlin/2026/01/exposed-1-0-is-now-available/)、[OracleDialect API](https://jetbrains.github.io/Exposed/api/exposed-core/org.jetbrains.exposed.sql.vendors/-oracle-dialect/index.html)
- Komapper：[GitHub](https://github.com/komapper/komapper)、[komapper-dialect-oracle](https://central.sonatype.com/artifact/org.komapper/komapper-dialect-oracle/)
- Ktorm：[v4.2.0 release](https://newreleases.io/project/github/kotlin-orm/ktorm/release/v4.2.0)
