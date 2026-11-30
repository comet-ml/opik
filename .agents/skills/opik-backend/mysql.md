# MySQL Patterns

## Always Use TransactionTemplate

```java
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class UserService {

    private final @NonNull TransactionTemplate transactionTemplate;

    // Read operations
    public UserResponse getUser(String id) {
        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(UserDao.class);
            return repository.findById(id)
                .orElseThrow(() -> new NotFoundException("User not found: '%s'".formatted(id)));
        });
    }

    // Write operations
    public UserResponse createUser(UserCreateRequest request) {
        return transactionTemplate.inTransaction(WRITE, handle -> {
            var repository = handle.attach(UserDao.class);
            var user = buildUser(request);
            return repository.create(user);
        });
    }
}
```

## Transaction Block Best Practices

Inside the transaction: only the statements that must share a snapshot or commit together. Build objects, compute,
call other services, log and record metrics outside it; return the rows from the transaction and work on them after.
Every extra millisecond inside holds locks, the read snapshot and a pooled connection longer.

```java
// ✅ GOOD - Only database operations inside transaction
public UserResponse createUser(UserCreateRequest request) {
    return transactionTemplate.inTransaction(WRITE, handle -> {
        var repository = handle.attach(UserDao.class);
        var user = buildUser(request);
        return repository.create(user);
    });
}

// ❌ BAD - Unrelated logic in transaction block
public UserResponse createUser(UserCreateRequest request) {
    return transactionTemplate.inTransaction(WRITE, handle -> {
        sendEmailNotification(request.getEmail());  // Don't!
        updateCache();  // Don't!

        var repository = handle.attach(UserDao.class);
        return repository.create(buildUser(request));
    });
}
```

## Locking

- No `FOR UPDATE` or `FOR SHARE` in features that tolerate brief inconsistency. Lock only for critical invariants.
- Background work never makes a user operation wait.
- Control concurrency optimistically (see Concurrency below); a lost race is skipped, retried or reported.
- Under REPEATABLE READ (the default), an `UPDATE` or `DELETE` that reads another table locks the rows it reads.
  Sweep orphans in two steps: a plain `SELECT` of the missing keys, then a delete by key. Ids that are gone never
  come back, so the read needs no lock.

## Concurrency

- A conditional write (compare-and-set) checks every precondition in its `WHERE` and changes values relative to the
  row (`SET count = count + 1`), so an earlier read can't let a stale decision through. Check the affected row count
  to know whether it won.
- Never use an `ON UPDATE` timestamp as a version: any write moves it. Use an explicit version column.

## Bulk Writes

- Find the keys with a plain read, then write or delete them in configured-size batches, one transaction per batch,
  with an iteration cap, so locks, binlog and rollback stay bounded. This applies to hand-triggered endpoints too.

## Indexes

- `EXPLAIN ANALYZE` each new query on realistic volume: no `type ALL`, no `filesort`, rows read close to rows returned.
- The index serves both the filter and the order.
- Replace an index that a new, wider one makes redundant.

## DAO Interface Pattern

- One DAO per table: all statements, row mappers, enum mappers and compare-and-set rules for a table live in it, so
  no file sees only part of the table's invariants.
- Callers return early on empty lists. Keep `@BindList` at its default `onEmpty = THROW`, so a missing check fails
  loudly instead of running `IN (null)`.

```java
@RegisterRowMapper(UserRowMapper.class)
public interface UserDao {

    @SqlQuery("SELECT * FROM users WHERE id = :id")
    Optional<User> findById(@Bind("id") String id);

    @SqlUpdate("INSERT INTO users (id, name, email, created_at) VALUES (:id, :name, :email, :createdAt)")
    @GetGeneratedKeys
    User create(@BindBean User user);
}
```
