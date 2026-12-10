package com.stratum.common.error;

public class ResourceNotFoundException extends StratumException {

    public ResourceNotFoundException(String resource, Object id) {
        super(ErrorCode.RESOURCE_NOT_FOUND, resource + " " + id + " was not found");
    }
}
