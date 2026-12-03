/*
 * Copyright 2022 - 2026 Anton Tananaev (anton@traccar.org)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.traccar.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.model.BaseModel;
import org.traccar.model.Device;
import org.traccar.model.Group;
import org.traccar.model.GroupedModel;
import org.traccar.model.Permission;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Condition;
import org.traccar.storage.query.Order;
import org.traccar.storage.query.Request;

import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;

public class DatabaseStorage extends Storage {

    private final Config config;
    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final String databaseType;
    private final Cache<String, int[]> typeCache = CacheBuilder.newBuilder().maximumSize(1000).build();

    @Inject
    public DatabaseStorage(Config config, DataSource dataSource, ObjectMapper objectMapper) {
        this.config = config;
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;

        try (var connection = dataSource.getConnection()) {
            databaseType = connection.getMetaData().getDatabaseProductName();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public <T> List<T> getObjects(Class<T> clazz, Request request) throws StorageException {
        try (var objects = getObjectsStream(clazz, request)) {
            return objects.toList();
        }
    }

    @Override
    public <T> Stream<T> getObjectsStream(Class<T> clazz, Request request) throws StorageException {
        StringBuilder query = new StringBuilder("SELECT ");
        if (request.getColumns() instanceof Columns.All) {
            query.append('*');
        } else {
            query.append(formatColumns(request.getColumns().getColumns(clazz, "set"), c -> c));
        }
        query.append(" FROM ").append(getStorageName(clazz));
        query.append(formatCondition(request.getCondition()));
        query.append(formatOrder(request.getOrder()));
        QueryBuilder builder = null;
        try {
            builder = QueryBuilder.create(config, dataSource, objectMapper, typeCache, query.toString(), false);
            List<Object> values = getConditionVariables(request.getCondition());
            for (int index = 0; index < values.size(); index++) {
                builder.setValue(index, values.get(index));
            }
            Stream<T> stream = builder.executeQueryStreamed(clazz, databaseType);
            builder = null;
            return stream;
        } catch (SQLException e) {
            throw new StorageException(e);
        } finally {
            if (builder != null) {
                try {
                    builder.close();
                } catch (SQLException ignored) {
                    // best effort
                }
            }
        }
    }

    @Override
    public <T> long addObject(T entity, Request request) throws StorageException {
        List<String> columns = request.getColumns().getColumns(entity.getClass(), "get");
        try (QueryBuilder builder = QueryBuilder.create(
                config, dataSource, objectMapper, typeCache, formatInsert(entity.getClass(), columns), true)) {
            builder.setObject(entity, columns);
            return builder.executeUpdate();
        } catch (SQLException e) {
            throw new StorageException(e);
        }
    }

    @Override
    public <T> List<Long> addObjects(List<T> entities, Request request) throws StorageException {
        if (databaseType.equals("Microsoft SQL Server")) {
            return super.addObjects(entities, request);
        }
        Class<?> entityClass = entities.getFirst().getClass();
        List<String> columns = request.getColumns().getColumns(entityClass, "get");
        try (QueryBuilder builder = QueryBuilder.create(
                config, dataSource, objectMapper, typeCache, formatInsert(entityClass, columns), true)) {
            for (T entity : entities) {
                builder.setObject(entity, columns);
                builder.addBatch();
            }
            List<Long> ids = builder.executeBatch();
            if (ids.size() != entities.size()) {
                throw new StorageException(
                        "Generated key count " + ids.size() + " does not match batch size " + entities.size());
            }
            return ids;
        } catch (SQLException e) {
            throw new StorageException(e);
        }
    }

    private String formatInsert(Class<?> entityClass, List<String> columns) throws StorageException {
        StringBuilder query = new StringBuilder("INSERT INTO ");
        query.append(getStorageName(entityClass));
        query.append("(");
        query.append(formatColumns(columns, c -> c));
        query.append(") VALUES (");
        query.append(formatColumns(columns, c -> "?"));
        query.append(")");
        return query.toString();
    }

    @Override
    public <T> void updateObject(T entity, Request request) throws StorageException {
        List<String> columns = request.getColumns().getColumns(entity.getClass(), "get");
        String query = formatUpdate(entity.getClass(), columns) + formatCondition(request.getCondition());
        try (QueryBuilder builder = QueryBuilder.create(
                config, dataSource, objectMapper, typeCache, query, false)) {
            builder.setObject(entity, columns);
            List<Object> values = getConditionVariables(request.getCondition());
            for (int index = 0; index < values.size(); index++) {
                builder.setValue(columns.size() + index, values.get(index));
            }
            builder.executeUpdate();
        } catch (SQLException e) {
            throw new StorageException(e);
        }
    }

    @Override
    public <T extends BaseModel> void updateObjects(List<T> entities, Columns columns) throws StorageException {
        var clazz = entities.getFirst().getClass();
        var names = columns.getColumns(clazz, "get");
        String query = formatUpdate(clazz, names) + " WHERE id = ?";
        try (QueryBuilder builder = QueryBuilder.create(
                config, dataSource, objectMapper, typeCache, query, false)) {
            for (T entity : entities) {
                builder.setObject(entity, names);
                builder.setLong(names.size(), entity.getId());
                builder.addBatch();
            }
            builder.executeUpdateBatch();
        } catch (SQLException e) {
            throw new StorageException(e);
        }
    }

    private String formatUpdate(Class<?> clazz, List<String> columns) throws StorageException {
        return "UPDATE " + getStorageName(clazz) + " SET " + formatColumns(columns, column -> column + " = ?");
    }

    @Override
    public void removeObject(Class<?> clazz, Request request) throws StorageException {
        StringBuilder query = new StringBuilder("DELETE FROM ");
        query.append(getStorageName(clazz));
        query.append(formatCondition(request.getCondition()));
        try (QueryBuilder builder = QueryBuilder.create(
                config, dataSource, objectMapper, typeCache, query.toString(), false)) {
            List<Object> values = getConditionVariables(request.getCondition());
            for (int index = 0; index < values.size(); index++) {
                builder.setValue(index, values.get(index));
            }
            builder.executeUpdate();
        } catch (SQLException e) {
            throw new StorageException(e);
        }
    }

    @Override
    public List<Permission> getPermissions(List<Permission> filters) throws StorageException {
        var query = new StringJoiner(" UNION ALL ");
        var values = new ArrayList<>();
        for (int i = 0; i < filters.size(); i++) {
            var filter = filters.get(i);
            var conditions = new LinkedList<Condition>();
            if (filter.getOwnerId() > 0) {
                conditions.add(new Condition.Equals(Permission.getKey(filter.getOwnerClass()), filter.getOwnerId()));
            }
            if (filter.getPropertyId() > 0) {
                conditions.add(new Condition.Equals(
                        Permission.getKey(filter.getPropertyClass()), filter.getPropertyId()));
            }
            var condition = Condition.merge(conditions);
            query.add("SELECT " + i + ", p.* FROM " + filter.getStorageName() + " p" + formatCondition(condition));
            values.addAll(getConditionVariables(condition));
        }
        try (QueryBuilder builder = QueryBuilder.create(
                config, dataSource, objectMapper, typeCache, query.toString(), false)) {
            for (int index = 0; index < values.size(); index++) {
                builder.setValue(index, values.get(index));
            }
            return builder.executePermissionsQuery(filters);
        } catch (SQLException e) {
            throw new StorageException(e);
        }
    }

    @Override
    public void addPermission(Permission permission) throws StorageException {
        var entries = permission.get().entrySet().stream().toList();
        StringBuilder query = new StringBuilder("INSERT INTO ");
        query.append(permission.getStorageName());
        query.append(" VALUES (");
        query.append(entries.stream().map(e -> "?").collect(Collectors.joining(", ")));
        query.append(")");
        try (QueryBuilder builder = QueryBuilder.create(
                config, dataSource, objectMapper, typeCache, query.toString(), true)) {
            for (int index = 0; index < entries.size(); index++) {
                builder.setLong(index, entries.get(index).getValue());
            }
            builder.executeUpdate();
        } catch (SQLException e) {
            throw new StorageException(e);
        }
    }

    @Override
    public void removePermission(Permission permission) throws StorageException {
        StringBuilder query = new StringBuilder("DELETE FROM ");
        query.append(permission.getStorageName());
        query.append(" WHERE ");
        query.append(Permission.getKey(permission.getOwnerClass())).append(" = ? AND ");
        query.append(Permission.getKey(permission.getPropertyClass())).append(" = ?");
        try (QueryBuilder builder = QueryBuilder.create(
                config, dataSource, objectMapper, typeCache, query.toString(), true)) {
            builder.setLong(0, permission.getOwnerId());
            builder.setLong(1, permission.getPropertyId());
            builder.executeUpdate();
        } catch (SQLException e) {
            throw new StorageException(e);
        }
    }

    private String getStorageName(Class<?> clazz) throws StorageException {
        StorageName storageName = clazz.getAnnotation(StorageName.class);
        if (storageName == null) {
            throw new StorageException("StorageName annotation is missing");
        }
        return storageName.value();
    }

    private List<Object> getConditionVariables(Condition genericCondition) {
        List<Object> results = new ArrayList<>();
        switch (genericCondition) {
            case null -> {}
            case Condition.Compare condition -> results.add(condition.getValue());
            case Condition.Between condition -> {
                results.add(condition.getFromValue());
                results.add(condition.getToValue());
            }
            case Condition.Binary condition -> {
                results.addAll(getConditionVariables(condition.getFirst()));
                results.addAll(getConditionVariables(condition.getSecond()));
            }
            case Condition.Contains condition -> {
                String value = "%" + condition.getValue().toLowerCase(Locale.ROOT) + "%";
                results.addAll(Collections.nCopies(condition.getColumns().size(), value));
            }
            case Condition.Permission condition -> {
                long conditionId = condition.getOwnerId() > 0 ? condition.getOwnerId() : condition.getPropertyId();
                results.add(conditionId);
                if (condition.getIncludeGroups()) {
                    results.add(conditionId);
                }
            }
            case Condition.LatestPositions condition -> {
                long period = config.getLong(Keys.DATABASE_POSITION_PERIOD);
                if (period > 0) {
                    results.add(new Date(System.currentTimeMillis() - period * 1000));
                }
                results.addAll(getConditionVariables(condition.getCondition()));
            }
            default -> {}
        }
        return results;
    }

    private String formatColumns(List<String> columns, Function<String, String> mapper) {
        return columns.stream().map(mapper).collect(Collectors.joining(", "));
    }

    private String formatCondition(Condition genericCondition) throws StorageException {
        return formatCondition(genericCondition, true);
    }

    private String formatCondition(Condition genericCondition, boolean appendWhere) throws StorageException {
        StringBuilder result = new StringBuilder();
        if (genericCondition != null) {
            if (appendWhere) {
                result.append(" WHERE ");
            }
            if (genericCondition instanceof Condition.Compare condition) {

                result.append(condition.getColumn());
                result.append(" ");
                result.append(condition.getOperator());
                result.append(" ?");

            } else if (genericCondition instanceof Condition.Between condition) {

                result.append(condition.getColumn());
                result.append(" BETWEEN ? AND ?");

            } else if (genericCondition instanceof Condition.Binary condition) {

                if (genericCondition instanceof Condition.Or) {
                    result.append('(');
                }
                result.append(formatCondition(condition.getFirst(), false));
                result.append(" ");
                result.append(condition.getOperator());
                result.append(" ");
                result.append(formatCondition(condition.getSecond(), false));
                if (genericCondition instanceof Condition.Or) {
                    result.append(')');
                }

            } else if (genericCondition instanceof Condition.Permission condition) {

                result.append("id IN (");
                result.append(formatPermissionQuery(condition));
                result.append(")");

            } else if (genericCondition instanceof Condition.Contains condition) {

                result.append('(');
                result.append(condition.getColumns().stream()
                        .map(column -> "LOWER(" + column + ") LIKE ?")
                        .collect(Collectors.joining(" OR ")));
                result.append(')');

            } else if (genericCondition instanceof Condition.LatestPositions condition) {

                long period = config.getLong(Keys.DATABASE_POSITION_PERIOD);
                if (period > 0) {
                    result.append("fixTime > ? AND ");
                }
                result.append("id IN (");
                result.append("SELECT positionId FROM ");
                result.append(getStorageName(Device.class));
                result.append(formatCondition(condition.getCondition()));
                result.append(")");

            }
        }
        return result.toString();
    }

    private String formatOrder(Order order) {
        StringBuilder result = new StringBuilder();
        if (order != null) {
            result.append(" ORDER BY ");
            for (int i = 0; i < order.getColumns().size(); i++) {
                if (i > 0) {
                    result.append(", ");
                }
                result.append(order.getColumns().get(i));
                if (order.getDescending()) {
                    result.append(" DESC");
                }
            }
            if (order.getLimit() > 0) {
                if (databaseType.equals("Microsoft SQL Server")) {
                    result.append(" OFFSET ");
                    result.append(order.getOffset());
                    result.append(" ROWS FETCH FIRST ");
                    result.append(order.getLimit());
                    result.append(" ROWS ONLY");
                } else {
                    result.append(" LIMIT ");
                    result.append(order.getLimit());
                    if (order.getOffset() > 0) {
                        result.append(" OFFSET ");
                        result.append(order.getOffset());
                    }
                }
            }
        }
        return result.toString();
    }

    private String formatPermissionQuery(Condition.Permission condition) throws StorageException {
        StringBuilder result = new StringBuilder();

        String outputKey;
        String conditionKey;
        if (condition.getOwnerId() > 0) {
            outputKey = Permission.getKey(condition.getPropertyClass());
            conditionKey = Permission.getKey(condition.getOwnerClass());
        } else {
            outputKey = Permission.getKey(condition.getOwnerClass());
            conditionKey = Permission.getKey(condition.getPropertyClass());
        }

        String storageName = Permission.getStorageName(condition.getOwnerClass(), condition.getPropertyClass());
        result.append("SELECT ");
        result.append(storageName).append('.').append(outputKey);
        result.append(" FROM ");
        result.append(storageName);
        result.append(" WHERE ");
        result.append(conditionKey);
        result.append(" = ?");

        if (condition.getIncludeGroups()) {

            boolean expandDevices;
            String groupStorageName;
            if (GroupedModel.class.isAssignableFrom(condition.getOwnerClass())) {
                expandDevices = Device.class.isAssignableFrom(condition.getOwnerClass());
                groupStorageName = Permission.getStorageName(Group.class, condition.getPropertyClass());
            } else {
                expandDevices = Device.class.isAssignableFrom(condition.getPropertyClass());
                groupStorageName = Permission.getStorageName(condition.getOwnerClass(), Group.class);
            }

            result.append(" UNION ");

            result.append("SELECT DISTINCT ");
            if (!expandDevices) {
                if (outputKey.equals("groupId")) {
                    result.append("all_groups.");
                } else {
                    result.append(groupStorageName).append('.');
                }
            }
            result.append(outputKey);
            result.append(" FROM ");
            result.append(groupStorageName);

            result.append(" INNER JOIN (");
            result.append("SELECT id as parentId, id as groupId FROM ");
            result.append(getStorageName(Group.class));
            result.append(" UNION ");
            result.append("SELECT groupId as parentId, id as groupId FROM ");
            result.append(getStorageName(Group.class));
            result.append(" WHERE groupId IS NOT NULL");
            result.append(" UNION ");
            result.append("SELECT g2.groupId as parentId, g1.id as groupId FROM ");
            result.append(getStorageName(Group.class));
            result.append(" AS g2");
            result.append(" INNER JOIN ");
            result.append(getStorageName(Group.class));
            result.append(" AS g1 ON g2.id = g1.groupId");
            result.append(" WHERE g2.groupId IS NOT NULL");
            result.append(") AS all_groups ON ");
            result.append(groupStorageName);
            result.append(".groupId = all_groups.parentId");

            if (expandDevices) {
                result.append(" INNER JOIN (");
                result.append("SELECT groupId as parentId, id as deviceId FROM ");
                result.append(getStorageName(Device.class));
                result.append(" WHERE groupId IS NOT NULL");
                result.append(") AS devices ON all_groups.groupId = devices.parentId");
            }

            result.append(" WHERE ");
            result.append(conditionKey);
            result.append(" = ?");

            return "SELECT * FROM (" + result + ") AS permissions";
        }

        return result.toString();
    }

}
