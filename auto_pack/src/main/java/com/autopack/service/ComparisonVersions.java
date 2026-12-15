package com.autopack.service;

import com.autopack.dto.VersionInfo;
import com.autopack.service.WorkstationModel.Version;
import com.autopack.util.ReleaseVersion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ComparisonVersions {
    private final WorkstationStore store;

    private boolean isBaseline(Version version, String type) {
        if ("B".equals(type)) return version.getVoidedAt() == null;
        return "SP".equals(type) && !store.mergedFrom(version).isEmpty();
    }

    void requireBaseline(Version version) {
        if (!isBaseline(version, ReleaseVersion.parse(version.getVersion()).getVersionType())) {
            throw new IllegalArgumentException("请选择已登记且未作废的 B 版本，或系统合并并登记的 SP 版本作为基准");
        }
    }

    private static final class Feature {
        final Version version;
        final BigInteger major, minor;
        final boolean supplement;

        Feature(Version version, VersionInfo info) {
            this.version = version;
            major = new BigInteger(info.getVersionNumber().split("\\.")[0]);
            supplement = info.getSupplementNumber() != null;
            minor = supplement ? new BigInteger(info.getSupplementNumber()) : BigInteger.ZERO;
        }

        boolean earlierThan(Feature target) {
            if (!target.supplement || version.getVoidedAt() != null
                    || !Objects.equals(version.getBatchNo(), target.version.getBatchNo())
                    || !version.getModule().equals(target.version.getModule())) return false;
            int order = major.compareTo(target.major);
            if (order != 0) return order < 0;
            if (supplement != target.supplement) return !supplement;
            return minor.compareTo(target.minor) < 0;
        }
    }

    static void requirePrevious(Version previous, Version current) {
        VersionInfo before = ReleaseVersion.parse(previous.getVersion()), after = ReleaseVersion.parse(current.getVersion());
        if (!"B".equals(before.getVersionType()) || !"B".equals(after.getVersionType())
                || !new Feature(previous, before).earlierThan(new Feature(current, after))) {
            throw new IllegalArgumentException("请选择同模块、同批次中编号早于该补充版的有效 B 版本");
        }
    }

    private static Map<String,Object> option(Version v) {
        Map<String,Object> item = new LinkedHashMap<>();
        item.put("id",v.getId()); item.put("version",v.getVersion()); item.put("module",v.getModule());
        item.put("batchNo",v.getBatchNo()); item.put("voided",v.getVoidedAt()!=null);
        return item;
    }

    public Map<String,Object> options() {
        List<Version> versions = store.versionList();
        versions.sort(Comparator.comparing((Version v) -> Objects.toString(v.getCreatedAt(),"")).reversed());
        List<Feature> features = new ArrayList<>();
        List<Map<String,Object>> baselines = new ArrayList<>(), merged = new ArrayList<>();
        List<Map<String,Object>> candidates = new ArrayList<>(), supplements = new ArrayList<>();
        for (Version version : versions) {
            VersionInfo info = ReleaseVersion.parse(version.getVersion());
            String type = info.getVersionType();
            if ("B".equals(type)) features.add(new Feature(version,info));
            if (isBaseline(version,type)) {
                Map<String,Object> item = option(version);
                baselines.add(item);
                if ("SP".equals(type)) merged.add(item);
            }
        }
        // Stable order keeps the most recently registered record first when a B number was reused.
        features.sort(Comparator.comparing((Feature f) -> f.major).thenComparing(f -> f.supplement)
                .thenComparing(f -> f.minor).reversed());
        Map<List<String>,List<Feature>> groups = new HashMap<>();
        for (Feature f : features) {
            if (f.version.getVoidedAt()!=null) continue;
            groups.computeIfAbsent(Arrays.asList(f.version.getModule(),f.version.getBatchNo()), k->new ArrayList<>()).add(f);
            candidates.add(option(f.version));
        }
        for (Feature target : features) {
            if (!target.supplement) continue;
            Map<String,Object> item = option(target.version);
            List<String> ids = new ArrayList<>();
            String previousId = null;
            for (Feature previous : groups.getOrDefault(Arrays.asList(target.version.getModule(),target.version.getBatchNo()), Collections.emptyList())) {
                if (!previous.earlierThan(target)) continue;
                ids.add(previous.version.getId());
                if (previousId == null && previous.major.equals(target.major)) previousId = previous.version.getId();
            }
            item.put("candidateIds",ids); item.put("predecessorId",previousId); supplements.add(item);
        }
        Map<String,Object> response = new LinkedHashMap<>();
        response.put("baselines",baselines); response.put("merged",merged);
        response.put("candidates",candidates); response.put("supplements",supplements);
        return response;
    }
}
