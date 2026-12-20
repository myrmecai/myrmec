// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.web; import ai.myrmec.checkpoint.dto.CheckpointTuple; import ai.myrmec.checkpoint.dto.ListResponse;
import ai.myrmec.checkpoint.dto.OkResponse; import ai.myrmec.checkpoint.dto.PutRequest; import ai.myrmec.checkpoint.dto.PutResponse;
import ai.myrmec.checkpoint.dto.PutWritesRequest; import ai.myrmec.checkpoint.service.CheckpointService; import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate; final class TransactionalCheckpointService extends CheckpointService {
    private final CheckpointService delegate;     private final TransactionTemplate transactionTemplate;     TransactionalCheckpointService(
            CheckpointService delegate,             TransactionTemplate transactionTemplate) {         super(null, null, null);
        this.delegate = delegate;         this.transactionTemplate = transactionTemplate;     }     @Override
    public PutResponse put(UUID ownerHostId, PutRequest request) {
        return transactionTemplate.execute(status -> delegate.put(ownerHostId, request));     }     @Override
    public OkResponse putWrites(UUID ownerHostId, PutWritesRequest request) {
        return transactionTemplate.execute(status -> delegate.putWrites(ownerHostId, request));     }     @Override
    public CheckpointTuple getTuple(             UUID ownerHostId,             String threadId,             String checkpointNs,
            String checkpointId) {         return delegate.getTuple(ownerHostId, threadId, checkpointNs, checkpointId);     }     @Override
    public ListResponse list(             UUID ownerHostId,             String threadId,             String checkpointNs,
            Integer limit,             String beforeJson,             String filterJson) {
        return delegate.list(ownerHostId, threadId, checkpointNs, limit, beforeJson, filterJson);     }     @Override
    public OkResponse deleteThread(UUID ownerHostId, String threadId) {
        return transactionTemplate.execute(status -> delegate.deleteThread(ownerHostId, threadId));     } }
