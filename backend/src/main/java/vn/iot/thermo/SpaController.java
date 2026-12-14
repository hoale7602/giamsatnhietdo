package vn.iot.thermo;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class SpaController {
    @GetMapping({"/", "/login", "/password", "/dashboard", "/devices/{id}", "/admin/users", "/admin/devices", "/admin/alerts", "/admin/ble"})
    public String index() { return "forward:/index.html"; }
}
