package com.liuxy.webpan.mount;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/mounts")
public class MountController {

    private final MountService mountService;

    public MountController(MountService mountService) {
        this.mountService = mountService;
    }

    @GetMapping
    public List<MountService.MountDto> list() {
        return mountService.list();
    }

    @PostMapping
    public MountService.MountDto create(@RequestBody MountService.MountRequest request) {
        return mountService.create(request);
    }

    @PutMapping("/{id}")
    public MountService.MountDto update(@PathVariable long id, @RequestBody MountService.MountRequest request) {
        return mountService.update(id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        mountService.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/scan")
    public Map<String, Boolean> scan(@PathVariable long id,
                                    @RequestParam(defaultValue = "false") boolean full) {
        return Map.of("started", mountService.scan(id, full));
    }
}
