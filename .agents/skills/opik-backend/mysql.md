# MySQL Transaction Patterns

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

## DAO Interface Pattern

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

## One DAO per Table

One DAO owns every statement on a table: its reads, its writes and its row mapper.

1. Add a new statement on a table to that table's existing DAO. Never create a second DAO for the same table.
2. To read another table, call that table's DAO or service. Don't select from it in your DAO.

Why: the owning DAO keeps the table's invariants in one place: its compare-and-set conditions, defaults and the
indexes its queries need. A second DAO on the same table breaks them without anyone noticing.

```java
// ❌ BAD - ReportDAO reads the projects table itself
@SqlQuery("SELECT id FROM projects WHERE workspace_id = :workspace_id AND id IN (<ids>)")
List<UUID> findExistingProjectIds(@Bind("workspace_id") String workspaceId, @BindList("ids") Set<UUID> ids);

// ✅ GOOD - the service asks the owner of the projects table
var existing = projectService.findByIds(workspaceId, ids);
```

## Don't Lock Another Domain's Rows

A DAO takes row locks only on its own table.

1. Never `SELECT ... FOR SHARE` or `SELECT ... FOR UPDATE` on another domain's table.
2. A `DELETE` or `UPDATE` that joins or subqueries another table takes locking reads on that table's rows too. Read
   the keys first with a plain `SELECT`, through that table's DAO, then write by key.

Why: a lock on another domain's rows makes its writes wait on your transaction, and its owners can't see the lock in
their own code. That is how deadlocks cross feature boundaries.

```sql
-- ❌ BAD - locks rows of projects, which this DAO doesn't own
DELETE r FROM reports r JOIN projects p ON p.id = r.project_id
WHERE p.workspace_id = :workspace_id;

-- ✅ GOOD - read the keys with a plain SELECT (no lock), then delete by key
DELETE FROM reports WHERE workspace_id = :workspace_id AND project_id IN (<project_ids>);
```
