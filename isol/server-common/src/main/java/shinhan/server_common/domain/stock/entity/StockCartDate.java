package shinhan.server_common.domain.stock.entity;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public class StockCartDate {
    private String stckBsopDate;
    private String stckOprc;
    private String stckHgpr;
    private String stckLwpr;
    private String stckClpr;
}
