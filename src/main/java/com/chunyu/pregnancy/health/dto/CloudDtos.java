package com.chunyu.pregnancy.health.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;

/**
 * 云健康档案的冻结 DTO。Jackson 全局开启 fail-on-unknown-properties，注解再明确拒绝未知字段；
 * 严格字段由单独的验证器补齐，绝不定义 Map 型自由输入或任意 JSON 透传接口。
 */
public final class CloudDtos {
  private CloudDtos() {}

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class ConsentRequest {
    public Boolean accepted;
    public String policyVersion;
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class ConsentResponse {
    public boolean accepted;
    public String policyVersion;

    public ConsentResponse() {}

    public ConsentResponse(boolean accepted, String policyVersion) {
      this.accepted = accepted;
      this.policyVersion = policyVersion;
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class SaveRequest {
    public String operationId;
    public Long expectedRevision;
    public CloudProfile profile;
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class ImportRequest extends SaveRequest {
    public Boolean ownershipConfirmed;
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class HealthRecord {
    public String id;
    public long revision;
    public CloudProfile profile;

    public HealthRecord() {}

    public HealthRecord(String id, long revision, CloudProfile profile) {
      this.id = id;
      this.revision = revision;
      this.profile = profile;
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class ListResponse {
    public List<HealthRecord> items;
    public boolean hasMore;

    public ListResponse() {}

    public ListResponse(List<HealthRecord> items, boolean hasMore) {
      this.items = items;
      this.hasMore = hasMore;
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class DeleteResponse {
    public String id;
    public boolean deleted;

    public DeleteResponse() {}

    public DeleteResponse(String id, boolean deleted) {
      this.id = id;
      this.deleted = deleted;
    }
  }

  /** CloudProfile 明确排除本机 label。 */
  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class CloudProfile {
    public String id;
    public Integer fetusCount;
    public String chorionicity;
    public String state;
    public SavedBasis basis;
    public List<MeasurementSession> records;
    public List<SavedBasis> basisHistory;
    public List<MeasurementSession> recordHistory;
    public List<CloudObservation> observations;
    public List<CloudAppointment> appointments;
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class SavedBasis {
    public String id;
    public String method;
    public String anchorDate;
    public String lmpEquivalent;
    public String edd;
    public List<String> referenceIds;
    public List<String> warnings;
    public BasisInput input;
    public String revisionId;
    public String createdAt;
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class BasisInput {
    public String method;
    public String date;
    public Integer embryoAgeDays;
    public Double crlMm;
    public Integer weeks;
    public Integer days;
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class MeasurementSession {
    public String fetus;
    public Map<String, RawInput> rawInputs;
    public Long reportedEfwGrams;
    public String basisRevisionId;
    public Integer revision;
    public String id;
    public String profileId;
    public String date;
    public Integer gaDays;
    public String standard;
    public Map<String, Double> measurements;
    public Double efwGrams;
    public String formulaVersion;
    public String referenceVersion;
  }

  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class RawInput {
    public String value;
    public String unit;
  }

  /** CloudObservation 排除年龄工具及 dob，不上传自由文本 values。 */
  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class CloudObservation {
    public String id;
    public String profileId;
    public String tool;
    public String date;
    public Integer gaDays;
    public String fetus;
    public Map<String, String> raw;
    public String unit;
    public Map<String, Double> normalized;
    public String status;
    public String formulaId;
    public List<String> referenceIds;
    public String createdAt;
    public Integer revision;
    public String supersedesId;
  }

  /** CloudAppointment 排除本机 name/location/note/reminder。 */
  @JsonIgnoreProperties(ignoreUnknown = false)
  public static class CloudAppointment {
    public String id;
    public String profileId;
    public String kind;
    public String date;
    public String time;
    public String status;
    public Integer revision;
  }
}
