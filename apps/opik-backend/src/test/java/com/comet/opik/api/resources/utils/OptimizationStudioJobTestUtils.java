package com.comet.opik.api.resources.utils;

import com.comet.opik.domain.OptimizationStudioJobMessage;
import com.comet.opik.infrastructure.EncryptionUtils;
import com.comet.opik.infrastructure.OptimizerJobCredentialConfig;
import com.comet.opik.infrastructure.queues.Queue;
import com.comet.opik.utils.JsonUtils;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.RandomUtils;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.codec.StringCodec;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@UtilityClass
public class OptimizationStudioJobTestUtils {

    public static final String OPTIMIZER_QUEUE_KEY = "rq:queue:%s".formatted(Queue.OPTIMIZER_CLOUD);

    public static byte[] randomJobCredentialKey() {
        return RandomUtils.secure().randomBytes(OptimizerJobCredentialConfig.KEY_BYTES);
    }

    /** Decrypts the job credential the way opik-python-backend's {@code job_credentials} does. */
    public static String decryptJobCredential(byte[] key, String token, UUID optimizationId, String workspaceId)
            throws GeneralSecurityException {
        assertThat(token).startsWith("v1:");
        byte[] payload = Base64.getDecoder().decode(token.substring("v1:".length()));
        byte[] associatedData = "%s:%s".formatted(optimizationId, workspaceId).getBytes(StandardCharsets.UTF_8);
        return new String(EncryptionUtils.openGcm(EncryptionUtils.aesKey(key), payload, associatedData),
                StandardCharsets.UTF_8);
    }

    /** The RQ job hash of this optimization's Studio job, if one is queued. */
    public static Optional<Map<String, Object>> findJobHash(RedissonReactiveClient redisClient, UUID optimizationId) {
        List<String> jobIds = redisClient.<String>getQueue(OPTIMIZER_QUEUE_KEY, StringCodec.INSTANCE).readAll()
                .block();
        return Optional.ofNullable(jobIds).orElse(List.of()).stream()
                .map(jobId -> redisClient.<String, Object>getMap("rq:job:%s".formatted(jobId), StringCodec.INSTANCE)
                        .readAllMap().block())
                .filter(hash -> hash != null && ((String) hash.get("data")).contains(optimizationId.toString()))
                .findFirst();
    }

    /** RQ data format: [function, null, [args...], {kwargs}]; args[0] is the message. */
    public static OptimizationStudioJobMessage jobMessage(Map<String, Object> jobHash) {
        return JsonUtils.treeToValue(JsonUtils.getJsonNodeFromString((String) jobHash.get("data")).get(2).get(0),
                OptimizationStudioJobMessage.class);
    }
}
