package lab.ticket;

import java.util.UUID;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.apache.ibatis.annotations.Mapper;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication
public class TicketApplication {
    public static void main(String[] args) {
        SpringApplication.run(TicketApplication.class, args);
    }
}

@RestController
class TicketController {
    private final TicketService service;

    TicketController(TicketService service) {
        this.service = service;
    }

    @PostMapping("/api/missing-item-tickets")
    ResponseEntity<TicketReceipt> submit(@Valid @RequestBody TicketRequest request) {
        TicketReceipt receipt = service.submit(request);
        HttpStatus status = receipt.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(receipt);
    }
}

record TicketRequest(
        @NotNull UUID applicationId,
        @NotNull @Positive Long orderLineId,
        @NotNull @Positive Integer missingQuantity) {
}

record TicketReceipt(long ticketNo, boolean created) {
}

@Service
class TicketService {
    private final TicketMapper mapper;

    TicketService(TicketMapper mapper) {
        this.mapper = mapper;
    }

    TicketReceipt submit(TicketRequest request) {
        Ticket ticket = new Ticket(request);
        try {
            mapper.insert(ticket);
            return new TicketReceipt(ticket.id, true);
        } catch (DuplicateKeyException duplicate) {
            // The failed INSERT and this read run as separate autocommit statements.
            Ticket existing = mapper.selectOne(Wrappers.<Ticket>query()
                    .select("id", "order_line_id", "missing_quantity")
                    .eq("application_id", ticket.applicationId));
            if (existing == null) {
                throw duplicate;
            }
            if (!existing.orderLineId.equals(ticket.orderLineId)
                    || !existing.missingQuantity.equals(ticket.missingQuantity)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This applicationId already belongs to a different request");
            }
            return new TicketReceipt(existing.id, false);
        }
    }
}

@Mapper
interface TicketMapper extends BaseMapper<Ticket> {
}

@TableName("missing_item_ticket")
class Ticket {
    @TableId(type = IdType.AUTO)
    Long id;
    String applicationId;
    Long orderLineId;
    Integer missingQuantity;

    Ticket() {
    }

    Ticket(TicketRequest request) {
        applicationId = request.applicationId().toString();
        orderLineId = request.orderLineId();
        missingQuantity = request.missingQuantity();
    }
}
