package com.autopack.service;

import java.util.*;

/** Test access to the package-private task diff. */
public final class DocumentSyncServiceAccess {
    private DocumentSyncServiceAccess() {}
    public static Map<String,Object> diff(List<WorkstationModel.ProductionTask> before,List<WorkstationModel.ProductionTask> after){return DocumentSyncService.taskDiff(before,after);}
}
